#!/usr/bin/env bash
# Builds the throwaway prefixes the runtime tests need, then prints the environment.
#
#   eval "$(bash runtime/tests/prepare-prefix.sh)"   # 之后直接跑 node --test runtime/tests/*.test.mjs
#
# Mirrors the "Install a throwaway patched DSH" + "Export the runtime test paths"
# steps of .github/workflows/ci.yml, so a laptop gets the same fixtures CI does.
# Everything lands in one directory (default: $TMPDIR/dsh-test-prefix) and is
# reusable: a second run reuses the node_modules already there.
#
# Requirements: Node >= 24 (the tests use zstdCompressSync and module.registerHooks),
# npm, python3, and the repo checked out at the root this script lives under.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
prefix="${DSH_TEST_PREFIX:-${TMPDIR:-/tmp}/dsh-test-prefix}"

while [ $# -gt 0 ]; do
  case "$1" in
    --prefix) prefix="${2:?--prefix needs a directory}"; shift 2 ;;
    --prefix=*) prefix="${1#--prefix=}"; shift ;;
    -h|--help) sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

node_major="$(node -p 'process.versions.node.split(".")[0]')"
if [ "$node_major" -lt 24 ]; then
  echo "Node >= 24 required (found $(node -v)): zstdCompressSync and module.registerHooks" >&2
  exit 1
fi

version="$(sed -nE 's/^DSH_VERSION="\$\{DSH_VERSION:-(.+)\}"$/\1/p' "$root/runtime/build-runtime.sh")"
pnpm_version="$(sed -nE 's/^PNPM_VERSION="\$\{PNPM_VERSION:-(.+)\}"$/\1/p' "$root/runtime/build-runtime.sh")"
[ -n "$version" ] && [ -n "$pnpm_version" ] || { echo "cannot read DSH_VERSION/PNPM_VERSION from runtime/build-runtime.sh" >&2; exit 1; }

mkdir -p "$prefix" "$prefix/pnpm" "$prefix/companion-task-source"

install_locked() { # <dest> <lock dir>
  local dest="$1" lock="$2"
  cp "$lock/package.json" "$lock/package-lock.json" "$dest/"
  npm ci --prefix "$dest" --ignore-scripts --no-audit --no-fund
}

echo "→ DSH $version into $prefix" >&2
install_locked "$prefix" "$root/runtime/locks/dsh-$version"
[ -f "$prefix/fs-local-original.js" ] || \
  cp "$prefix/node_modules/@deepseek-ai/dsh-fs-local/lib/index.js" "$prefix/fs-local-original.js"
python3 -I "$root/runtime/lib/rtbuild.py" patch-dsh \
  --prefix "$prefix" --dsh-version "$version" --target android >&2

echo "→ pnpm $pnpm_version into $prefix/pnpm" >&2
install_locked "$prefix/pnpm" "$root/runtime/locks/pnpm-$pnpm_version"

python3 -I "$root/runtime/tests/fixtures/prepare-companion-task-source.py" \
  --node-modules "$prefix/node_modules" --target android \
  --out "$prefix/companion-task-source" >&2

# The bridge's own extraction dependency, same as CI installs before the tests.
npm ci --prefix "$root/runtime/bridge/dsh-go-bridge" --ignore-scripts --omit=optional --no-audit --no-fund >&2

cat <<EOF
export DSH_PREFIX="$prefix"
export DSH_TEST_PREFIX="$prefix"
export COMPANION_TASK_HARNESS="$prefix/companion-task-source"
export PNPM_BIN="$prefix/pnpm/node_modules/pnpm/bin/pnpm.mjs"
export DSH_INSTALL="$prefix/node_modules/@deepseek-ai/dsh"
export DSH_TOOLS_DIR="$prefix/node_modules/@deepseek-ai/dsh-tools"
export DSH_FS_LOCAL_ORIGINAL_JS="$prefix/fs-local-original.js"
EOF
