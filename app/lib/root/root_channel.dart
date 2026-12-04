// Root mode (Android): the app runs `su` on the phone and hands the guest a `sudo` / `su` shim.
// This file is the only place that knows the channel's shape; the page and the state above it
// deal in [RootStatus] and [RootExecResult].

import 'dart:async';
import 'dart:io';

import 'package:flutter/services.dart';

/// What the phone's root manager answered the last time we asked.
class RootStatus {
  const RootStatus({
    this.enabled = false,
    this.available = false,
    this.manager = 'unknown',
    this.version = '',
    this.uid = -1,
    this.suPath = '',
    this.detail = '',
    this.scope = RootScope.write,
    this.approval = RootApproval.danger,
    this.paymentGuard = 0,
    this.acknowledged = false,
    this.engineRoot = false,
    this.engineRootAllowed = false,
    this.engineRootActive = false,
    this.engineRootUsed = false,
    this.engineRootLast,
    this.engineRootFallback,
    this.listening = false,
    this.requests = 0,
    this.logs = const [],
    this.messages = const [],
  });

  /// The person turned the switch on.
  final bool enabled;

  /// `su -c id` came back as uid 0.
  final bool available;

  /// `kernelsu`, `magisk`, `apatch` or `unknown`.
  final String manager;
  final String version;
  final int uid;
  final String suPath;

  /// `su_missing`, `not_granted`, `timeout`, or empty.
  final String detail;

  /// 只读 / 读写 / 完全权限；见 [RootScope]。
  final RootScope scope;

  /// 写操作是否放行（读写与完全权限都放行）。
  bool get writeAccess => scope != RootScope.read;

  /// 完全权限：不再询问，命令直接执行。
  bool get fullAccess => scope == RootScope.full;

  final RootApproval approval;

  /// 支付保护覆盖的包名数量：这一条不可关闭。
  final int paymentGuard;

  final bool acknowledged;

  /// 完全权限档的额外一步：让整个引擎以 root 运行，而不只是单条命令。
  final bool engineRoot;

  /// 这一档能不能打开：Root 模式开着，且范围是完全权限。
  final bool engineRootAllowed;

  /// 下次启动是否真的以 root 拉起引擎。
  final bool engineRootActive;

  /// 至少有一次启动是以 root 跑的：rootfs 里可能有 root 所有的文件。
  final bool engineRootUsed;

  /// 上一次启动是否真的以 root 跑；null 表示本次还没启动过引擎。
  final bool? engineRootLast;

  /// 上一次想以 root 跑但没成的原因：`suMissing` / `notGranted`。
  final String? engineRootFallback;

  /// The bridge the guest talks to is listening.
  final bool listening;

  /// Commands served to the guest since the engine started.
  final int requests;

  /// Audit trail: command, exit code, whether it was refused.
  final List<RootLogEntry> logs;

  /// Bridge and shell messages for the diagnostics card.
  final List<String> messages;

  static RootStatus fromMap(Map<Object?, Object?> map) {
    T? pick<T>(String key) => map[key] is T ? map[key] as T : null;
    final logs = <RootLogEntry>[];
    final raw = map['logs'];
    if (raw is List) {
      for (final item in raw) {
        if (item is Map) logs.add(RootLogEntry.fromMap(item));
      }
    }
    final messages = <String>[];
    final rawMessages = map['messages'];
    if (rawMessages is List) {
      for (final item in rawMessages) {
        if (item is String) messages.add(item);
      }
    }
    return RootStatus(
      enabled: pick<bool>('enabled') ?? false,
      available: pick<bool>('available') ?? false,
      manager: pick<String>('manager') ?? 'unknown',
      version: pick<String>('version') ?? '',
      uid: pick<int>('uid') ?? -1,
      suPath: pick<String>('suPath') ?? '',
      detail: pick<String>('detail') ?? '',
      scope: RootScope.parse(pick<String>('scope'), writeAccess: pick<bool>('writeAccess')),
      approval: RootApproval.parse(pick<String>('approval')),
      paymentGuard: pick<int>('paymentGuard') ?? 0,
      acknowledged: pick<bool>('acknowledged') ?? false,
      engineRoot: pick<bool>('engineRoot') ?? false,
      engineRootAllowed: pick<bool>('engineRootAllowed') ?? false,
      engineRootActive: pick<bool>('engineRootActive') ?? false,
      engineRootUsed: pick<bool>('engineRootUsed') ?? false,
      engineRootLast: pick<bool>('engineRootLast'),
      engineRootFallback: pick<String>('engineRootFallback'),
      listening: pick<bool>('listening') ?? false,
      requests: pick<int>('requests') ?? 0,
      logs: logs,
      messages: messages,
    );
  }
}

/// 三档访问范围，和 Android 侧的 `RootPolicy.SCOPE_*` 一一对应。
enum RootScope {
  /// 只读：写操作在调 `su` 之前就被拒。
  read('read'),

  /// 读写：危险命令按确认级别弹给用户。
  write('write'),

  /// 完全权限：不再询问，模型直接拿 root。支付保护仍然生效。
  full('full');

  const RootScope(this.wire);

  final String wire;

  static RootScope parse(String? value, {bool? writeAccess}) {
    for (final item in RootScope.values) {
      if (item.wire == value) return item;
    }
    // 老版本只存了一个布尔：true 是读写，false 是只读。
    if (writeAccess != null) return writeAccess ? RootScope.write : RootScope.read;
    return RootScope.write;
  }
}

enum RootApproval {
  /// Never ask; the switch is the only gate.
  off('off'),

  /// Ask for commands whose blast radius the app can see (deleting /data, flashing, wiping).
  danger('danger'),

  /// Ask for every root command.
  always('always');

  const RootApproval(this.wire);

  final String wire;

  static RootApproval parse(String? value) =>
      RootApproval.values.firstWhere((item) => item.wire == value, orElse: () => RootApproval.danger);
}

class RootLogEntry {
  const RootLogEntry({required this.at, required this.command, required this.exit, this.denied, this.durationMs = 0});

  final DateTime at;
  final String command;
  final int exit;

  /// `read_only_scope`, `denied`, `timeout`… when the app refused instead of running it.
  final String? denied;
  final int durationMs;

  static RootLogEntry fromMap(Map<Object?, Object?> map) {
    final millis = map['at'] is int ? map['at'] as int : 0;
    return RootLogEntry(
      at: DateTime.fromMillisecondsSinceEpoch(millis),
      command: map['command'] is String ? map['command'] as String : '',
      exit: map['exit'] is int ? map['exit'] as int : -1,
      denied: map['denied'] is String ? map['denied'] as String : null,
      durationMs: map['durationMs'] is int ? map['durationMs'] as int : 0,
    );
  }
}

class RootExecResult {
  const RootExecResult({this.exit = -1, this.output = '', this.truncated = false, this.timedOut = false, this.error});

  final int exit;
  final String output;
  final bool truncated;
  final bool timedOut;
  final String? error;

  bool get ok => error == null && exit == 0;

  static RootExecResult fromMap(Map<Object?, Object?> map) => RootExecResult(
    exit: map['exit'] is int ? map['exit'] as int : -1,
    output: map['output'] is String ? map['output'] as String : '',
    truncated: map['truncated'] == true,
    timedOut: map['timedOut'] == true,
    error: map['error'] is String ? map['error'] as String : null,
  );
}

/// A command waiting for the person's tap; the app is blocked until [RootChannel.approve] runs.
class RootConfirmRequest {
  const RootConfirmRequest({required this.id, required this.command, required this.reason});

  final String id;
  final String command;

  /// `danger` (matches the destructive list) or `always`.
  final String reason;
}

class RootChannel {
  static const _methods = MethodChannel('dsh/root');
  static const _events = EventChannel('dsh/root/events');

  bool get supported => Platform.isAndroid;

  Future<RootStatus> status() async {
    final map = await _methods.invokeMethod<Map<Object?, Object?>>('status');
    return RootStatus.fromMap(map ?? const {});
  }

  /// Runs `su -c id`: this is the call that makes the manager show its own dialog.
  Future<RootStatus> refresh() async {
    await _methods.invokeMethod<Map<Object?, Object?>>('refresh');
    return status();
  }

  Future<RootStatus> setEnabled(bool enabled) async {
    await _methods.invokeMethod<Map<Object?, Object?>>('setEnabled', {'enabled': enabled});
    return status();
  }

  Future<RootStatus> setPolicy({RootScope? scope, RootApproval? approval}) async {
    await _methods.invokeMethod<Map<Object?, Object?>>('setPolicy', {
      'scope': scope?.wire,
      'approval': approval?.wire,
    });
    return status();
  }

  /// 只在完全权限档可用：让整个引擎以 root 启动（下次启动生效）。
  Future<RootStatus> setEngineRoot(bool enabled) async {
    await _methods.invokeMethod<Map<Object?, Object?>>('setEngineRoot', {'enabled': enabled});
    return status();
  }

  /// 把 rootfs 里 root 所有的文件收回 App uid；大目录上要跑一阵。
  Future<void> restoreOwnership() => _methods.invokeMethod<void>('restoreOwnership');

  Future<void> acknowledge() => _methods.invokeMethod<void>('acknowledge');

  Future<RootExecResult> exec(String command, {int? timeoutMs}) async {
    final map = await _methods.invokeMethod<Map<Object?, Object?>>('exec', {
      'command': command,
      'timeoutMs': timeoutMs,
    });
    return RootExecResult.fromMap(map ?? const {});
  }

  Future<void> approve(String id, bool allow) => _methods.invokeMethod<void>('approve', {'id': id, 'allow': allow});

  Future<void> clearLog() => _methods.invokeMethod<void>('clearLog');

  /// Status snapshots and confirmation requests, as the app sends them.
  Stream<Map<Object?, Object?>> events() => _events.receiveBroadcastStream().where((event) => event is Map).cast();
}
