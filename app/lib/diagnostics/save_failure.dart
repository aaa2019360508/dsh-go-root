import 'package:flutter/foundation.dart';

/// A write the app can survive losing (a preference, a cached list) failed.
///
/// These are not thrown: a lost preference must not take a screen down with it.
/// They are not silent either — [FlutterError.reportError] goes through the
/// app's own handler (`AppErrorLog.install`), so the failure shows up in the
/// diagnostics panel with its stack instead of vanishing.
void reportSaveFailure(String what, Object error, StackTrace stack) {
  FlutterError.reportError(
    FlutterErrorDetails(
      exception: error,
      stack: stack,
      library: 'dsh',
      context: ErrorDescription('saving $what'),
    ),
  );
}
