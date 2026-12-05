import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:droidfile_server/main.dart';

void main() {
  testWidgets('dashboard starts and stops the server', (
    WidgetTester tester,
  ) async {
    final control = _FakeServerControl();
    await tester.pumpWidget(DroidFileServerApp(serverControl: control));
    await tester.pumpAndSettle();

    expect(find.text('Stopped'), findsOneWidget);
    await tester.scrollUntilVisible(
      find.text('Start Server'),
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.text('Start Server'));
    await tester.pumpAndSettle();

    expect(find.text('Running'), findsOneWidget);
    expect(find.text('http://192.168.1.20:8080'), findsOneWidget);

    await tester.scrollUntilVisible(
      find.text('Stop Server'),
      240,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.text('Stop Server'));
    await tester.pumpAndSettle();

    expect(find.text('Stopped'), findsOneWidget);
    await control.close();
  });
}

class _FakeServerControl implements ServerControl {
  final StreamController<ServerStatus> _updates =
      StreamController<ServerStatus>.broadcast();

  ServerStatus _current = const ServerStatus(status: 'stopped', port: 8080);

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

  Future<void> close() => _updates.close();
}
