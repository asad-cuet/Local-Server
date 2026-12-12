import 'dart:async';

import 'package:droidfile_server/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets(
    'the calculator is the home screen and does not start the server',
    (WidgetTester tester) async {
      final control = _FakeServerControl();
      await tester.pumpWidget(DroidFileServerApp(serverControl: control));
      await tester.pumpAndSettle();

      expect(
        find.byKey(const ValueKey('calculator-expression')),
        findsOneWidget,
      );
      expect(find.text('DroidFile Server'), findsNothing);
      expect(control._current.status, 'stopped');
      expect(
        Theme.of(
          tester.element(find.byKey(const ValueKey('calculator-expression'))),
        ).brightness,
        Brightness.dark,
      );
      expect(find.byTooltip('History'), findsOneWidget);
      expect(find.byTooltip('Angle mode: DEG'), findsOneWidget);
      expect(
        find.byKey(const ValueKey('calculator-scientific-keypad')),
        findsOneWidget,
      );
      expect(find.byKey(const ValueKey('calculator-keypad')), findsOneWidget);

      await control.close();
    },
  );

  testWidgets('the exact expression opens the server and clears on return', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '723427000',
    );
    await _pressEquals(tester);

    expect(find.text('DroidFile Server'), findsOneWidget);
    expect(control._current.status, 'stopped');

    final startButton = find.text('Start Server');
    await tester.scrollUntilVisible(
      startButton,
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(startButton);
    await tester.pumpAndSettle();
    expect(control._current.status, 'running');

    final stopButton = find.text('Stop Server');
    await tester.scrollUntilVisible(
      stopButton,
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(stopButton);
    await tester.pumpAndSettle();
    expect(control._current.status, 'stopped');

    await tester.tap(find.byTooltip('Back to calculator'));
    await tester.pumpAndSettle();
    expect(
      tester
          .widget<TextField>(
            find.byKey(const ValueKey('calculator-expression')),
          )
          .controller!
          .text,
      isEmpty,
    );

    await control.close();
  });

  testWidgets('storage status shows loading until native access is known', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl()
      ..storageRootCompleter = Completer<StorageRoot>();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '723427000',
    );
    final equalsButton = find.byKey(const ValueKey('calculator-key-='));
    await tester.ensureVisible(equalsButton);
    await tester.tap(equalsButton);
    await tester.pump();
    await tester.pump(const Duration(seconds: 1));

    expect(find.text('Checking...'), findsOneWidget);
    expect(find.text('No folder selected'), findsNothing);

    control.storageRootCompleter!.complete(
      const StorageRoot(
        selected: true,
        accessible: true,
        writable: true,
        name: 'DCIM',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('DCIM'), findsOneWidget);
    expect(find.text('Read and write'), findsOneWidget);

    await control.close();
  });

  testWidgets('dashboard refreshes server status when the app resumes', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '723427000',
    );
    await _pressEquals(tester);
    await tester.pumpAndSettle();
    expect(
      tester
          .widget<Text>(find.byKey(const ValueKey('server-status-label')))
          .data,
      'Stopped',
    );

    control._current = const ServerStatus(
      status: 'running',
      ipAddress: '192.168.1.20',
      port: 8080,
    );
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    await tester.pump();
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();

    expect(
      tester
          .widget<Text>(find.byKey(const ValueKey('server-status-label')))
          .data,
      'Running',
    );
    await control.close();
  });

  testWidgets('automatic startup is disabled by default and can be enabled', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '723427000',
    );
    await _pressEquals(tester);
    await tester.pumpAndSettle();

    expect(find.text('Notification settings'), findsNothing);
    final autoStartSwitch = find.byKey(const ValueKey('auto-start-switch'));
    await tester.scrollUntilVisible(
      autoStartSwitch,
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.ensureVisible(autoStartSwitch);
    await tester.pumpAndSettle();
    expect(
      find.textContaining('when Android permits foreground-service startup'),
      findsOneWidget,
    );
    expect(tester.widget<SwitchListTile>(autoStartSwitch).value, isFalse);
    await tester.tap(autoStartSwitch);
    await tester.pumpAndSettle();
    expect(control._autoStartEnabled, isTrue);
    expect(tester.widget<SwitchListTile>(autoStartSwitch).value, isTrue);

    await control.close();
  });

  testWidgets('background and Wi-Fi recovery preferences are persisted', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '723427000',
    );
    await _pressEquals(tester);
    await tester.pumpAndSettle();

    final backgroundSwitch = find.byKey(
      const ValueKey('keep-background-switch'),
    );
    final recoverySwitch = find.byKey(const ValueKey('wifi-recovery-switch'));
    await tester.scrollUntilVisible(
      backgroundSwitch,
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.ensureVisible(backgroundSwitch);
    await tester.pumpAndSettle();

    expect(tester.widget<SwitchListTile>(backgroundSwitch).value, isTrue);
    expect(tester.widget<SwitchListTile>(recoverySwitch).value, isTrue);

    await tester.tap(backgroundSwitch);
    await tester.pumpAndSettle();
    await tester.tap(recoverySwitch);
    await tester.pumpAndSettle();
    expect(control._keepBackgroundEnabled, isFalse);
    expect(control._wifiRecoveryEnabled, isFalse);

    await control.close();
  });

  testWidgets('incorrect shortcut-like expressions calculate normally', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();

    final expressionField = find.byKey(const ValueKey('calculator-expression'));
    await tester.enterText(expressionField, '723426');
    await _pressEquals(tester);
    expect(find.text('DroidFile Server'), findsNothing);
    expect(_resultText(tester), '723426');

    await tester.ensureVisible(find.byKey(const ValueKey('calculator-key-C')));
    await tester.tap(find.byKey(const ValueKey('calculator-key-C')));
    await tester.enterText(expressionField, '0723427000');
    await _pressEquals(tester);
    expect(find.text('DroidFile Server'), findsNothing);
    expect(_resultText(tester), '723427000');

    await control.close();
  });

  testWidgets('ordinary expressions use mathematical precedence', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const ValueKey('calculator-expression')),
      '2+3×4',
    );
    await _pressEquals(tester);

    expect(find.text('DroidFile Server'), findsNothing);
    expect(_resultText(tester), '14');
    await control.close();
  });
}

Future<void> _pressEquals(WidgetTester tester) async {
  final equalsButton = find.byKey(const ValueKey('calculator-key-='));
  await tester.ensureVisible(equalsButton);
  await tester.tap(equalsButton);
  await tester.pumpAndSettle();
}

String _resultText(WidgetTester tester) =>
    tester.widget<Text>(find.byKey(const ValueKey('calculator-result'))).data!;

class _FakeServerControl implements ServerControl {
  final StreamController<ServerStatus> _updates =
      StreamController<ServerStatus>.broadcast();

  ServerStatus _current = const ServerStatus(status: 'stopped', port: 8080);
  bool _autoStartEnabled = false;
  bool _keepBackgroundEnabled = true;
  bool _wifiRecoveryEnabled = true;
  Completer<StorageRoot>? storageRootCompleter;

  @override
  Stream<ServerStatus> get statusUpdates => _updates.stream;

  @override
  Future<ServerStatus> getServerStatus() async => _current;

  @override
  Future<ServerStatus> startServer() async {
    _current = const ServerStatus(
      status: 'running',
      ipAddress: '192.168.1.20',
      port: 8080,
    );
    _updates.add(_current);
    return _current;
  }

  @override
  Future<ServerStatus> stopServer() async {
    _current = const ServerStatus(status: 'stopped', port: 8080);
    _updates.add(_current);
    return _current;
  }

  @override
  Future<StorageRoot> getStorageRoot() =>
      storageRootCompleter?.future ??
      Future.value(
        const StorageRoot(selected: false, accessible: false, writable: false),
      );

  @override
  Future<StorageRoot> chooseStorageRoot() async => const StorageRoot(
    selected: true,
    accessible: true,
    writable: true,
    name: 'Download',
  );

  @override
  Future<AutoStartSettings> getAutoStartSettings() async => AutoStartSettings(
    enabled: _autoStartEnabled,
    keepBackgroundEnabled: _keepBackgroundEnabled,
    wifiRecoveryEnabled: _wifiRecoveryEnabled,
  );

  @override
  Future<AutoStartSettings> setAutoStartEnabled(bool enabled) async {
    _autoStartEnabled = enabled;
    return getAutoStartSettings();
  }

  @override
  Future<AutoStartSettings> setKeepBackgroundEnabled(bool enabled) async {
    _keepBackgroundEnabled = enabled;
    return getAutoStartSettings();
  }

  @override
  Future<AutoStartSettings> setWifiRecoveryEnabled(bool enabled) async {
    _wifiRecoveryEnabled = enabled;
    return getAutoStartSettings();
  }

  @override
  Future<void> requestNotificationPermission() async {}

  Future<void> close() => _updates.close();
}
