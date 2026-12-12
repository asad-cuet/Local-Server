import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'calculator_expression.dart';

void main() {
  runApp(const DroidFileServerApp());
}

class DroidFileServerApp extends StatelessWidget {
  const DroidFileServerApp({super.key, this.serverControl});

  final ServerControl? serverControl;

  @override
  Widget build(BuildContext context) {
    final control = serverControl ?? const MethodChannelServerControl();
    return MaterialApp(
      title: 'Calculator',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme:
            ColorScheme.fromSeed(
              seedColor: const Color(0xFFFF6D00),
              brightness: Brightness.dark,
            ).copyWith(
              primary: const Color(0xFFFF6D00),
              secondary: const Color(0xFFFF6D00),
              surface: Colors.black,
            ),
        scaffoldBackgroundColor: Colors.black,
        useMaterial3: true,
      ),
      home: ScientificCalculatorScreen(serverControl: control),
    );
  }
}

class ScientificCalculatorScreen extends StatefulWidget {
  const ScientificCalculatorScreen({super.key, required this.serverControl});

  final ServerControl serverControl;

  @override
  State<ScientificCalculatorScreen> createState() =>
      _ScientificCalculatorScreenState();
}

class _ScientificCalculatorScreenState
    extends State<ScientificCalculatorScreen> {
  static const _scientificKeys = [
    _CalculatorKey('(', '(', _CalculatorKeyAction.input),
    _CalculatorKey(')', ')', _CalculatorKeyAction.input),
    _CalculatorKey('!', '!', _CalculatorKeyAction.input),
    _CalculatorKey('x²', '', _CalculatorKeyAction.square),
    _CalculatorKey('^', '^', _CalculatorKeyAction.input),
    _CalculatorKey('1/x', '', _CalculatorKeyAction.reciprocal),
    _CalculatorKey('√', 'sqrt(', _CalculatorKeyAction.input),
    _CalculatorKey('sin', 'sin(', _CalculatorKeyAction.input),
    _CalculatorKey('cos', 'cos(', _CalculatorKeyAction.input),
    _CalculatorKey('tan', 'tan(', _CalculatorKeyAction.input),
    _CalculatorKey('asin', 'asin(', _CalculatorKeyAction.input),
    _CalculatorKey('acos', 'acos(', _CalculatorKeyAction.input),
    _CalculatorKey('atan', 'atan(', _CalculatorKeyAction.input),
    _CalculatorKey('ln', 'ln(', _CalculatorKeyAction.input),
    _CalculatorKey('log', 'log(', _CalculatorKeyAction.input),
    _CalculatorKey('π', 'π', _CalculatorKeyAction.input),
    _CalculatorKey('e', 'e', _CalculatorKeyAction.input),
    _CalculatorKey('EXP', 'e', _CalculatorKeyAction.input),
  ];

  static const _basicKeys = [
    _CalculatorKey('C', '', _CalculatorKeyAction.clear),
    _CalculatorKey('×', '×', _CalculatorKeyAction.input),
    _CalculatorKey('÷', '÷', _CalculatorKeyAction.input),
    _CalculatorKey('DEL', '', _CalculatorKeyAction.delete),
    _CalculatorKey('7', '7', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('8', '8', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('9', '9', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('−', '−', _CalculatorKeyAction.input),
    _CalculatorKey('4', '4', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('5', '5', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('6', '6', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('+', '+', _CalculatorKeyAction.input),
    _CalculatorKey('1', '1', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('2', '2', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('3', '3', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('%', '%', _CalculatorKeyAction.input),
    _CalculatorKey('±', '', _CalculatorKeyAction.sign),
    _CalculatorKey('0', '0', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('.', '.', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('=', '', _CalculatorKeyAction.evaluate),
  ];

  final _expressionController = TextEditingController();
  final List<_CalculationHistoryEntry> _history = [];
  AngleMode _angleMode = AngleMode.degrees;
  String _result = '';
  String? _lastAnswer;
  bool _justEvaluated = false;

  @override
  void dispose() {
    _expressionController.dispose();
    super.dispose();
  }

  void _handleKey(_CalculatorKey key) {
    switch (key.action) {
      case _CalculatorKeyAction.input:
        _appendInput(key.value);
        break;
      case _CalculatorKeyAction.clear:
        _clear();
        break;
      case _CalculatorKeyAction.delete:
        _deleteLast();
        break;
      case _CalculatorKeyAction.evaluate:
        _evaluate();
        break;
      case _CalculatorKeyAction.square:
        _squareExpression();
        break;
      case _CalculatorKeyAction.reciprocal:
        _wrapExpression('1/(', ')');
        break;
      case _CalculatorKeyAction.sign:
        _toggleSign();
        break;
      case _CalculatorKeyAction.answer:
        if (_lastAnswer != null) _appendInput(_lastAnswer!);
        break;
    }
  }

  void _appendInput(String value) {
    final continuesResult = const {
      '+',
      '−',
      '×',
      '÷',
      '^',
      '%',
      '!',
      ')',
    }.contains(value);
    setState(() {
      if (_justEvaluated) {
        _expressionController.text = continuesResult ? (_lastAnswer ?? '') : '';
        _justEvaluated = false;
      }
      _expressionController.text += value;
      _moveCursorToEnd();
      _result = '';
    });
  }

  void _clear() {
    setState(() {
      _expressionController.clear();
      _result = '';
      _justEvaluated = false;
    });
  }

  void _deleteLast() {
    final expression = _expressionController.text;
    if (expression.isEmpty) return;
    setState(() {
      _expressionController.text = expression.substring(
        0,
        expression.length - 1,
      );
      _moveCursorToEnd();
      _result = '';
      _justEvaluated = false;
    });
  }

  void _wrapExpression(String prefix, String suffix) {
    final expression = _expressionController.text;
    setState(() {
      _expressionController.text = expression.isEmpty
          ? prefix
          : '$prefix$expression$suffix';
      _moveCursorToEnd();
      _result = '';
      _justEvaluated = false;
    });
  }

  void _squareExpression() {
    if (_expressionController.text.isEmpty) {
      _appendInput('0^2');
      return;
    }
    _wrapExpression('(', ')^2');
  }

  void _toggleSign() {
    final expression = _expressionController.text;
    if (expression.isEmpty) {
      _appendInput('−');
      return;
    }
    setState(() {
      _expressionController.text = expression.startsWith('−')
          ? expression.substring(1)
          : '−($expression)';
      _moveCursorToEnd();
      _result = '';
      _justEvaluated = false;
    });
  }

  void _moveCursorToEnd() {
    _expressionController.selection = TextSelection.collapsed(
      offset: _expressionController.text.length,
    );
  }

  void _onExpressionChanged(String value) {
    setState(() {
      _result = '';
      _justEvaluated = false;
    });
  }

  void _evaluate() {
    final expression = _expressionController.text;
    if (CalculatorExpression.isFileServerShortcut(expression)) {
      _clear();
      FocusScope.of(context).unfocus();
      Navigator.of(context).push(
        MaterialPageRoute<void>(
          builder: (_) => ServerDashboard(serverControl: widget.serverControl),
        ),
      );
      return;
    }

    try {
      final result = CalculatorExpression.evaluate(
        expression,
        angleMode: _angleMode,
      );
      final formattedResult = _formatResult(result);
      setState(() {
        _result = formattedResult;
        _lastAnswer = formattedResult;
        _justEvaluated = true;
        _history.insert(
          0,
          _CalculationHistoryEntry(expression, formattedResult),
        );
        if (_history.length > 8) _history.removeLast();
      });
    } on FormatException {
      setState(() {
        _result = 'Error';
        _justEvaluated = true;
      });
    }
  }

  String _formatResult(double value) {
    if (value == 0) return '0';
    if (value.abs() <= 1e15 && value == value.roundToDouble()) {
      return value.toInt().toString();
    }
    final formatted = value.toStringAsPrecision(12);
    if (formatted.contains('e')) return formatted.replaceAll('e+', 'e');
    return formatted.replaceFirst(RegExp(r'\.?0+$'), '');
  }

  void _restoreHistory(_CalculationHistoryEntry entry) {
    setState(() {
      _expressionController.text = entry.expression;
      _moveCursorToEnd();
      _result = entry.result;
      _justEvaluated = true;
    });
  }

  void _toggleAngleMode() {
    setState(() {
      _angleMode = _angleMode == AngleMode.degrees
          ? AngleMode.radians
          : AngleMode.degrees;
    });
  }

  Future<void> _showHistory() => showModalBottomSheet<void>(
    context: context,
    backgroundColor: const Color(0xFF171717),
    showDragHandle: true,
    builder: (context) => SafeArea(
      child: SingleChildScrollView(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text('History', style: Theme.of(context).textTheme.titleLarge),
              const SizedBox(height: 8),
              if (_history.isEmpty)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 24),
                  child: Text('No calculations yet'),
                )
              else
                for (final entry in _history)
                  ListTile(
                    contentPadding: EdgeInsets.zero,
                    title: Text(
                      entry.expression,
                      textAlign: TextAlign.right,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    subtitle: Text(
                      entry.result,
                      textAlign: TextAlign.right,
                      style: Theme.of(context).textTheme.titleMedium
                          ?.copyWith(color: const Color(0xFFFF6D00)),
                    ),
                    onTap: () {
                      Navigator.of(context).pop();
                      _restoreHistory(entry);
                    },
                  ),
            ],
          ),
        ),
      ),
    ),
  );

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 520),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12),
              child: LayoutBuilder(
                builder: (context, constraints) {
                  final keyHeight = ((constraints.maxHeight - 52 - 72 - 52) / 8)
                      .clamp(34.0, 62.0)
                      .toDouble();
                  return Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      SizedBox(
                        height: 56,
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            _buildToolbarButton(
                              tooltip: 'History',
                              icon: Icons.history,
                              onPressed: _showHistory,
                            ),
                            _buildToolbarButton(
                              tooltip:
                                  'Angle mode: ${_angleMode == AngleMode.degrees ? 'DEG' : 'RAD'}',
                              icon: Icons.calculate_outlined,
                              badge: _angleMode == AngleMode.degrees
                                  ? 'DEG'
                                  : 'RAD',
                              onPressed: _toggleAngleMode,
                            ),
                          ],
                        ),
                      ),
                      Expanded(child: _buildDisplay(theme)),
                      _buildKeyGrid(
                        key: const ValueKey('calculator-scientific-keypad'),
                        keys: _scientificKeys,
                        columns: 6,
                        keyHeight: keyHeight,
                        spacing: 6,
                        isScientific: true,
                      ),
                      const SizedBox(height: 8),
                      _buildKeyGrid(
                        key: const ValueKey('calculator-keypad'),
                        keys: _basicKeys,
                        columns: 4,
                        keyHeight: keyHeight,
                        spacing: 8,
                        isScientific: false,
                      ),
                    ],
                  );
                },
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildDisplay(ThemeData theme) => SingleChildScrollView(
    reverse: true,
    child: Padding(
      padding: const EdgeInsets.fromLTRB(4, 12, 4, 8),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        mainAxisAlignment: MainAxisAlignment.end,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          TextField(
            key: const ValueKey('calculator-expression'),
            controller: _expressionController,
            onChanged: _onExpressionChanged,
            keyboardType: const TextInputType.numberWithOptions(
              decimal: true,
              signed: true,
            ),
            textAlign: TextAlign.right,
            maxLines: 2,
            style: theme.textTheme.headlineMedium?.copyWith(
              color: const Color(0xFFD8D8D8),
              fontWeight: FontWeight.w400,
            ),
            cursorColor: const Color(0xFFFF6D00),
            decoration: const InputDecoration(
              border: InputBorder.none,
              isDense: true,
            ),
          ),
          if (_result.isNotEmpty)
            Text(
              _result,
              key: const ValueKey('calculator-result'),
              textAlign: TextAlign.right,
              style: theme.textTheme.displaySmall?.copyWith(
                color: Colors.white,
                fontWeight: FontWeight.w400,
              ),
            )
          else
            const SizedBox(
              height: 1,
              child: Text(
                ' ',
                key: ValueKey('calculator-result'),
                textAlign: TextAlign.right,
              ),
            ),
          if (_lastAnswer != null)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton(
                onPressed: () => _handleKey(
                  const _CalculatorKey('', '', _CalculatorKeyAction.answer),
                ),
                style: TextButton.styleFrom(
                  foregroundColor: const Color(0xFFBBBBBB),
                  padding: const EdgeInsets.symmetric(horizontal: 8),
                  minimumSize: const Size(44, 36),
                ),
                child: const Text('Ans'),
              ),
            ),
        ],
      ),
    ),
  );

  Widget _buildToolbarButton({
    required String tooltip,
    required IconData icon,
    required VoidCallback onPressed,
    String? badge,
  }) => Tooltip(
    message: tooltip,
    child: Material(
      color: const Color(0xFF1E1E1E),
      shape: const CircleBorder(side: BorderSide(color: Color(0xFF383838))),
      child: IconButton(
        onPressed: onPressed,
        constraints: const BoxConstraints.tightFor(width: 56, height: 56),
        icon: Stack(
          clipBehavior: Clip.none,
          children: [
            Icon(icon, color: const Color(0xFFE0E0E0), size: 25),
            if (badge != null)
              Positioned(
                right: -12,
                bottom: -7,
                child: DecoratedBox(
                  decoration: const BoxDecoration(
                    color: Color(0xFF1E1E1E),
                    borderRadius: BorderRadius.all(Radius.circular(4)),
                  ),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 2),
                    child: Text(
                      badge,
                      style: const TextStyle(
                        color: Color(0xFFFF6D00),
                        fontSize: 8,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                ),
              ),
          ],
        ),
      ),
    ),
  );

  Widget _buildKeyGrid({
    required Key key,
    required List<_CalculatorKey> keys,
    required int columns,
    required double keyHeight,
    required double spacing,
    required bool isScientific,
  }) => LayoutBuilder(
    builder: (context, constraints) {
      final itemWidth =
          (constraints.maxWidth - spacing * (columns - 1)) / columns;
      return GridView.builder(
        key: key,
        shrinkWrap: true,
        physics: const NeverScrollableScrollPhysics(),
        itemCount: keys.length,
        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: columns,
          childAspectRatio: itemWidth / keyHeight,
          crossAxisSpacing: spacing,
          mainAxisSpacing: spacing,
        ),
        itemBuilder: (context, index) =>
            _buildKey(keys[index], isScientific: isScientific),
      );
    },
  );

  Widget _buildKey(_CalculatorKey key, {required bool isScientific}) {
    final isEquals = key.action == _CalculatorKeyAction.evaluate;
    final foregroundColor = isEquals || !isScientific
        ? Colors.white
        : const Color(0xFFD0D0D0);
    final child = key.label == 'DEL'
        ? const Icon(Icons.backspace_outlined, size: 22)
        : Text(
            key.label,
            style: TextStyle(
              fontSize: isScientific
                  ? (key.label.length > 3 ? 12 : 16)
                  : (key.numeric ? 25 : 23),
              fontWeight: key.numeric ? FontWeight.w500 : FontWeight.w400,
            ),
          );
    return KeyedSubtree(
      key: ValueKey('calculator-key-${key.label}'),
      child: FilledButton(
        onPressed: () => _handleKey(key),
        style: FilledButton.styleFrom(
          backgroundColor: isEquals
              ? const Color(0xFFFF6D00)
              : const Color(0xFF191919),
          foregroundColor: foregroundColor,
          padding: EdgeInsets.zero,
          shape: const StadiumBorder(
            side: BorderSide(color: Color(0xFF303030)),
          ),
        ),
        child: child,
      ),
    );
  }
}

enum _CalculatorKeyAction {
  input,
  clear,
  delete,
  evaluate,
  square,
  reciprocal,
  sign,
  answer,
}

class _CalculatorKey {
  const _CalculatorKey(
    this.label,
    this.value,
    this.action, {
    this.numeric = false,
  });

  final String label;
  final String value;
  final _CalculatorKeyAction action;
  final bool numeric;
}

class _CalculationHistoryEntry {
  const _CalculationHistoryEntry(this.expression, this.result);

  final String expression;
  final String result;
}

class ServerStatus {
  const ServerStatus({
    required this.status,
    required this.port,
    this.ipAddress,
    this.errorMessage,
    bool? serviceRunning,
    bool? listenerRunning,
    bool? wifiConnected,
    this.recoveryStatus = 'idle',
    this.uiConnected = false,
    this.notificationPermissionGranted = true,
  }) : serviceRunning = serviceRunning ?? status != 'stopped',
       listenerRunning = listenerRunning ?? status == 'running',
       wifiConnected = wifiConnected ?? ipAddress != null;

  factory ServerStatus.fromMap(Map<Object?, Object?> map) {
    final status = map['status'] as String? ?? 'stopped';
    final ipAddress = map['ipAddress'] as String?;
    return ServerStatus(
      status: status,
      ipAddress: ipAddress,
      port: map['port'] as int? ?? 8080,
      errorMessage: map['errorMessage'] as String?,
      serviceRunning: map['serviceRunning'] as bool? ?? status != 'stopped',
      listenerRunning: map['listenerRunning'] as bool? ?? status == 'running',
      wifiConnected: map['wifiConnected'] as bool? ?? ipAddress != null,
      recoveryStatus: map['recoveryStatus'] as String? ?? 'idle',
      uiConnected: map['uiConnected'] as bool? ?? false,
      notificationPermissionGranted:
          map['notificationPermissionGranted'] as bool? ?? true,
    );
  }

  final String status;
  final String? ipAddress;
  final int port;
  final String? errorMessage;
  final bool serviceRunning;
  final bool listenerRunning;
  final bool wifiConnected;
  final String recoveryStatus;
  final bool uiConnected;
  final bool notificationPermissionGranted;

  String? get url => ipAddress == null ? null : 'http://$ipAddress:$port';

  bool get isRunning => status == 'running' && listenerRunning;
  bool get isStarting => status == 'starting';
  bool get isWaitingForWifi => status == 'waitingForWifi';
}

class StorageRoot {
  const StorageRoot({
    required this.selected,
    required this.accessible,
    required this.writable,
    this.name,
  });

  factory StorageRoot.fromMap(Map<Object?, Object?> map) {
    return StorageRoot(
      selected: map['selected'] as bool? ?? false,
      accessible: map['accessible'] as bool? ?? false,
      writable: map['writable'] as bool? ?? false,
      name: map['name'] as String?,
    );
  }

  final bool selected;
  final bool accessible;
  final bool writable;
  final String? name;
}

class AutoStartSettings {
  const AutoStartSettings({
    required this.enabled,
    this.bootMessage,
    this.keepBackgroundEnabled = true,
    this.wifiRecoveryEnabled = true,
  });

  factory AutoStartSettings.fromMap(Map<Object?, Object?> map) =>
      AutoStartSettings(
        enabled: map['enabled'] as bool? ?? false,
        bootMessage: map['bootMessage'] as String?,
        keepBackgroundEnabled: map['keepBackgroundEnabled'] as bool? ?? true,
        wifiRecoveryEnabled: map['wifiRecoveryEnabled'] as bool? ?? true,
      );

  final bool enabled;
  final String? bootMessage;
  final bool keepBackgroundEnabled;
  final bool wifiRecoveryEnabled;
}

abstract interface class ServerControl {
  Stream<ServerStatus> get statusUpdates;
  Future<ServerStatus> getServerStatus();
  Future<ServerStatus> startServer();
  Future<ServerStatus> stopServer();
  Future<StorageRoot> getStorageRoot();
  Future<StorageRoot> chooseStorageRoot();
  Future<AutoStartSettings> getAutoStartSettings();
  Future<AutoStartSettings> setAutoStartEnabled(bool enabled);
  Future<AutoStartSettings> setKeepBackgroundEnabled(bool enabled);
  Future<AutoStartSettings> setWifiRecoveryEnabled(bool enabled);
  Future<void> requestNotificationPermission();
}

class MethodChannelServerControl implements ServerControl {
  const MethodChannelServerControl();

  static const _methodChannel = MethodChannel(
    'com.example.droidfileserver/server',
  );
  static const _eventChannel = EventChannel(
    'com.example.droidfileserver/server_status',
  );

  @override
  Stream<ServerStatus> get statusUpdates => _eventChannel
      .receiveBroadcastStream()
      .map((event) => ServerStatus.fromMap(event as Map<Object?, Object?>));

  @override
  Future<ServerStatus> getServerStatus() => _invoke('getServerStatus');

  @override
  Future<ServerStatus> startServer() => _invoke('startServer');

  @override
  Future<ServerStatus> stopServer() => _invoke('stopServer');

  @override
  Future<StorageRoot> getStorageRoot() => _invokeStorage('getStorageRoot');

  @override
  Future<StorageRoot> chooseStorageRoot() =>
      _invokeStorage('chooseStorageRoot');

  @override
  Future<AutoStartSettings> getAutoStartSettings() =>
      _invokeAutoStart('getAutoStartSettings');

  @override
  Future<AutoStartSettings> setAutoStartEnabled(bool enabled) async {
    return _setAutoStartPreference('setAutoStartEnabled', enabled);
  }

  @override
  Future<AutoStartSettings> setKeepBackgroundEnabled(bool enabled) =>
      _setAutoStartPreference('setKeepBackgroundEnabled', enabled);

  @override
  Future<AutoStartSettings> setWifiRecoveryEnabled(bool enabled) =>
      _setAutoStartPreference('setWifiRecoveryEnabled', enabled);

  @override
  Future<void> requestNotificationPermission() =>
      _methodChannel.invokeMethod<void>('requestNotificationPermission');

  Future<AutoStartSettings> _setAutoStartPreference(
    String method,
    bool enabled,
  ) async {
    final result = await _methodChannel.invokeMapMethod<Object?, Object?>(
      method,
      {'enabled': enabled},
    );
    if (result == null) {
      throw PlatformException(
        code: 'EMPTY_SERVER_SETTINGS',
        message: 'Android returned no server settings.',
      );
    }
    return AutoStartSettings.fromMap(result);
  }

  Future<ServerStatus> _invoke(String method) async {
    final result = await _methodChannel.invokeMapMethod<Object?, Object?>(
      method,
    );
    if (result == null) {
      throw PlatformException(
        code: 'EMPTY_SERVER_STATUS',
        message: 'The Android server returned no status.',
      );
    }
    return ServerStatus.fromMap(result);
  }

  Future<StorageRoot> _invokeStorage(String method) async {
    final result = await _methodChannel.invokeMapMethod<Object?, Object?>(
      method,
    );
    if (result == null) {
      throw PlatformException(
        code: 'EMPTY_STORAGE_STATUS',
        message: 'Android returned no storage access status.',
      );
    }
    return StorageRoot.fromMap(result);
  }

  Future<AutoStartSettings> _invokeAutoStart(String method) async {
    final result = await _methodChannel.invokeMapMethod<Object?, Object?>(
      method,
    );
    if (result == null) {
      throw PlatformException(
        code: 'EMPTY_AUTO_START_SETTINGS',
        message: 'Android returned no automatic startup settings.',
      );
    }
    return AutoStartSettings.fromMap(result);
  }
}

class ServerDashboard extends StatefulWidget {
  const ServerDashboard({super.key, required this.serverControl});

  final ServerControl serverControl;

  @override
  State<ServerDashboard> createState() => _ServerDashboardState();
}

class _ServerDashboardState extends State<ServerDashboard>
    with WidgetsBindingObserver {
  late ServerStatus _status = const ServerStatus(status: 'stopped', port: 8080);
  StorageRoot _storageRoot = const StorageRoot(
    selected: false,
    accessible: false,
    writable: false,
  );
  AutoStartSettings _autoStartSettings = const AutoStartSettings(
    enabled: false,
  );
  StreamSubscription<ServerStatus>? _statusSubscription;
  bool _isBusy = false;
  bool _isStorageBusy = false;
  bool _isStorageStatusLoading = true;
  bool _storageStatusUnavailable = false;
  bool _isAutoStartBusy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _statusSubscription = widget.serverControl.statusUpdates.listen(
      _setStatus,
      onError: _showChannelError,
    );
    _refreshStatus();
    _refreshStorageRoot();
    _refreshAutoStartSettings();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _statusSubscription?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refreshStatus();
  }

  Future<void> _refreshStatus() async {
    try {
      _setStatus(await widget.serverControl.getServerStatus());
    } on PlatformException catch (error) {
      _showMessage(error.message ?? 'Unable to read server status.');
    } on Exception catch (error) {
      _showMessage('Unable to read server status: $error');
    }
  }

  Future<void> _refreshStorageRoot() async {
    try {
      _setStorageRoot(await widget.serverControl.getStorageRoot());
    } on PlatformException catch (error) {
      if (mounted) setState(() => _storageStatusUnavailable = true);
      _showMessage(error.message ?? 'Unable to read storage access status.');
    } on Exception catch (error) {
      if (mounted) setState(() => _storageStatusUnavailable = true);
      _showMessage('Unable to read storage access status: $error');
    } finally {
      if (mounted) setState(() => _isStorageStatusLoading = false);
    }
  }

  Future<void> _refreshAutoStartSettings() async {
    try {
      final settings = await widget.serverControl.getAutoStartSettings();
      if (mounted) setState(() => _autoStartSettings = settings);
    } on PlatformException catch (error) {
      _showMessage(
        error.message ?? 'Unable to read automatic startup settings.',
      );
    } on Exception catch (error) {
      _showMessage('Unable to read automatic startup settings: $error');
    }
  }

  Future<void> _setAutoStartEnabled(bool enabled) async {
    setState(() => _isAutoStartBusy = true);
    try {
      final settings = await widget.serverControl.setAutoStartEnabled(enabled);
      if (mounted) setState(() => _autoStartSettings = settings);
    } on PlatformException catch (error) {
      _showMessage(error.message ?? 'Unable to update automatic startup.');
    } on Exception catch (error) {
      _showMessage('Unable to update automatic startup: $error');
    } finally {
      if (mounted) setState(() => _isAutoStartBusy = false);
    }
  }

  Future<void> _setKeepBackgroundEnabled(bool enabled) async {
    await _updateServerSettings(
      () => widget.serverControl.setKeepBackgroundEnabled(enabled),
    );
  }

  Future<void> _setWifiRecoveryEnabled(bool enabled) async {
    await _updateServerSettings(
      () => widget.serverControl.setWifiRecoveryEnabled(enabled),
    );
  }

  Future<void> _updateServerSettings(
    Future<AutoStartSettings> Function() update,
  ) async {
    setState(() => _isAutoStartBusy = true);
    try {
      final settings = await update();
      if (mounted) setState(() => _autoStartSettings = settings);
    } on PlatformException catch (error) {
      _showMessage(error.message ?? 'Unable to update server settings.');
    } on Exception catch (error) {
      _showMessage('Unable to update server settings: $error');
    } finally {
      if (mounted) setState(() => _isAutoStartBusy = false);
    }
  }

  Future<void> _chooseStorageRoot() async {
    setState(() => _isStorageBusy = true);
    try {
      _setStorageRoot(await widget.serverControl.chooseStorageRoot());
      if (mounted) _showMessage('Shared storage folder is ready.');
    } on PlatformException catch (error) {
      if (error.code != 'STORAGE_SELECTION_CANCELLED') {
        _showMessage(error.message ?? 'Unable to select a storage folder.');
      }
    } on Exception catch (error) {
      _showMessage('Unable to select a storage folder: $error');
    } finally {
      if (mounted) setState(() => _isStorageBusy = false);
    }
  }

  Future<void> _runAction(Future<ServerStatus> Function() action) async {
    setState(() => _isBusy = true);
    try {
      _setStatus(await action());
    } on PlatformException catch (error) {
      _showMessage(error.message ?? 'The server request failed.');
      await _refreshStatus();
    } on Exception catch (error) {
      _showMessage('The server request failed: $error');
    } finally {
      if (mounted) setState(() => _isBusy = false);
    }
  }

  Future<void> _requestNotificationPermission() async {
    try {
      await widget.serverControl.requestNotificationPermission();
      await _refreshStatus();
    } on PlatformException catch (error) {
      _showMessage(
        error.message ?? 'Unable to request notification permission.',
      );
    } on Exception catch (error) {
      _showMessage('Unable to request notification permission: $error');
    }
  }

  void _setStatus(ServerStatus status) {
    if (mounted) setState(() => _status = status);
  }

  void _setStorageRoot(StorageRoot storageRoot) {
    if (mounted) {
      setState(() {
        _storageRoot = storageRoot;
        _storageStatusUnavailable = false;
      });
    }
  }

  void _showChannelError(Object error) {
    _showMessage('Server status updates failed: $error');
  }

  void _showMessage(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(message)));
  }

  @override
  Widget build(BuildContext context) {
    final canStart =
        !_status.isRunning &&
        !_status.isStarting &&
        _status.status != 'stopping';
    final canStop = _status.serviceRunning || _status.status != 'stopped';

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'Back to calculator',
          onPressed: () => Navigator.of(context).maybePop(),
          icon: const Icon(Icons.arrow_back),
        ),
        title: const Text('DroidFile Server'),
        actions: [
          IconButton(
            tooltip: 'Refresh status',
            onPressed: _isBusy ? null : _refreshStatus,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 720),
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              _buildStatusCard(context),
              const SizedBox(height: 12),
              _buildAccessCard(context),
              const SizedBox(height: 12),
              _buildStorageCard(context),
              const SizedBox(height: 12),
              _buildAutoStartCard(context),
              const SizedBox(height: 16),
              Wrap(
                alignment: WrapAlignment.center,
                spacing: 12,
                runSpacing: 12,
                children: [
                  FilledButton.icon(
                    style: FilledButton.styleFrom(
                      minimumSize: const Size(156, 48),
                    ),
                    onPressed: !_isBusy && canStart
                        ? () => _runAction(widget.serverControl.startServer)
                        : null,
                    icon: const Icon(Icons.play_arrow),
                    label: const Text('Start Server'),
                  ),
                  OutlinedButton.icon(
                    style: OutlinedButton.styleFrom(
                      minimumSize: const Size(156, 48),
                    ),
                    onPressed: !_isBusy && canStop
                        ? () => _runAction(widget.serverControl.stopServer)
                        : null,
                    icon: const Icon(Icons.stop),
                    label: const Text('Stop Server'),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Text(
                'Use a trusted Wi-Fi network. Local HTTP does not encrypt credentials or file contents.',
                style: Theme.of(context).textTheme.bodySmall,
                textAlign: TextAlign.center,
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildStorageCard(BuildContext context) {
    final theme = Theme.of(context);
    final status = _isStorageStatusLoading
        ? 'Checking...'
        : _storageStatusUnavailable
        ? 'Unable to check access'
        : !_storageRoot.selected
        ? 'No folder selected'
        : !_storageRoot.accessible
        ? 'Permission unavailable'
        : _storageRoot.writable
        ? 'Read and write'
        : 'Read-only access';

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Row(
          children: [
            Icon(Icons.folder_outlined, color: theme.colorScheme.primary),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    _isStorageStatusLoading
                        ? 'Checking storage access'
                        : _storageStatusUnavailable
                        ? 'Status unavailable'
                        : _storageRoot.accessible
                        ? _storageRoot.name ?? 'Selected folder'
                        : 'Choose a folder',
                    style: theme.textTheme.titleSmall,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  const SizedBox(height: 3),
                  Text(status, style: theme.textTheme.bodySmall),
                  const SizedBox(height: 3),
                  Text(
                    'Only this folder and its descendants are accessible.',
                    style: theme.textTheme.bodySmall,
                  ),
                ],
              ),
            ),
            OutlinedButton.icon(
              onPressed: _isStorageBusy || _isStorageStatusLoading
                  ? null
                  : _chooseStorageRoot,
              icon: _isStorageBusy || _isStorageStatusLoading
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.folder_open),
              label: Text(
                _isStorageStatusLoading
                    ? 'Checking'
                    : _storageRoot.accessible
                    ? 'Change'
                    : 'Choose',
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildStatusCard(BuildContext context) {
    final theme = Theme.of(context);
    final isRunning = _status.isRunning;
    final isStarting = _status.isStarting;
    final isWaiting = _status.isWaitingForWifi;
    final color = isRunning
        ? Colors.green
        : isWaiting
        ? Colors.orange
        : _status.status == 'error'
        ? theme.colorScheme.error
        : theme.colorScheme.outline;
    final statusLabel = switch (_status.status) {
      'running' => 'Running',
      'starting' => 'Starting',
      'stopping' => 'Stopping',
      'waitingForWifi' => 'Waiting for Wi-Fi',
      'waitingForRecovery' => 'Waiting for recovery',
      'error' => 'Error',
      _ => 'Stopped',
    };

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  isRunning
                      ? Icons.check_circle
                      : isWaiting
                      ? Icons.wifi_find
                      : Icons.circle,
                  color: color,
                  size: 18,
                ),
                const SizedBox(width: 8),
                Text(
                  statusLabel,
                  key: const ValueKey('server-status-label'),
                  style: theme.textTheme.titleLarge,
                ),
                const Spacer(),
                if (isStarting || _isBusy)
                  const SizedBox(
                    width: 22,
                    height: 22,
                    child: CircularProgressIndicator(
                      strokeWidth: 2,
                      value: null,
                    ),
                  ),
              ],
            ),
            if (isWaiting) ...[
              const SizedBox(height: 8),
              Text(
                'The server will start when Wi-Fi becomes available.',
                style: theme.textTheme.bodySmall,
              ),
            ],
            if (_status.status == 'waitingForRecovery') ...[
              const SizedBox(height: 8),
              const Text(
                'Wi-Fi is connected. Start the server or enable automatic Wi-Fi recovery.',
              ),
            ],
            const SizedBox(height: 8),
            _InfoRow(
              label: 'Service',
              value: _status.serviceRunning ? 'Active' : 'Inactive',
            ),
            const SizedBox(height: 4),
            _InfoRow(
              label: 'Listener',
              value: _status.listenerRunning ? 'Healthy' : 'Unavailable',
            ),
            const SizedBox(height: 4),
            _InfoRow(
              label: 'Recovery',
              value: _recoveryLabel(_status.recoveryStatus),
            ),
            const SizedBox(height: 4),
            _InfoRow(
              label: 'Dashboard',
              value: _status.uiConnected ? 'Connected' : 'Disconnected',
            ),
            if (_status.errorMessage case final message?) ...[
              const SizedBox(height: 12),
              Text(message, style: TextStyle(color: theme.colorScheme.error)),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildAccessCard(BuildContext context) {
    final theme = Theme.of(context);
    final address = _status.ipAddress;
    final url = _status.url;

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _InfoRow(
              label: 'Wi-Fi',
              value: _status.wifiConnected ? 'Connected' : 'Disconnected',
            ),
            const SizedBox(height: 8),
            _InfoRow(label: 'LAN IP', value: address ?? 'Unavailable'),
            const SizedBox(height: 8),
            _InfoRow(label: 'Port', value: '${_status.port}'),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: _InfoRow(label: 'URL', value: url ?? 'Unavailable'),
                ),
                if (url != null)
                  IconButton(
                    tooltip: 'Copy URL',
                    onPressed: () async {
                      await Clipboard.setData(ClipboardData(text: url));
                      if (mounted) _showMessage('Access URL copied.');
                    },
                    icon: const Icon(Icons.copy),
                  ),
              ],
            ),
            const Divider(height: 20),
            Row(
              children: [
                Icon(
                  Icons.lock_outline,
                  size: 18,
                  color: theme.colorScheme.primary,
                ),
                const SizedBox(width: 8),
                Text(
                  'Authentication required',
                  style: theme.textTheme.bodyMedium,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildAutoStartCard(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      child: Column(
        children: [
          SwitchListTile(
            key: const ValueKey('keep-background-switch'),
            secondary: Icon(
              Icons.cloud_done_outlined,
              color: theme.colorScheme.primary,
            ),
            title: const Text('Keep File Server running in the background'),
            subtitle: const Text(
              'Keep the foreground service active when Calculator is closed. Disable to stop it when Calculator leaves the foreground.',
            ),
            value: _autoStartSettings.keepBackgroundEnabled,
            onChanged: _isAutoStartBusy ? null : _setKeepBackgroundEnabled,
          ),
          SwitchListTile(
            key: const ValueKey('auto-start-switch'),
            secondary: Icon(
              Icons.restart_alt,
              color: theme.colorScheme.primary,
            ),
            title: const Text('Auto-start after reboot'),
            subtitle: const Text(
              'Restore the enabled server after reboot when Android permits foreground-service startup.',
            ),
            value: _autoStartSettings.enabled,
            onChanged: _isAutoStartBusy ? null : _setAutoStartEnabled,
          ),
          SwitchListTile(
            key: const ValueKey('wifi-recovery-switch'),
            secondary: Icon(Icons.wifi_find, color: theme.colorScheme.primary),
            title: const Text('Recover after Wi-Fi reconnects'),
            subtitle: const Text(
              'Recheck the listener and current LAN address when Wi-Fi reconnects.',
            ),
            value: _autoStartSettings.wifiRecoveryEnabled,
            onChanged: _isAutoStartBusy ? null : _setWifiRecoveryEnabled,
          ),
          if (!_status.notificationPermissionGranted)
            ListTile(
              key: const ValueKey('notification-permission-tile'),
              leading: Icon(
                Icons.notifications_off_outlined,
                color: theme.colorScheme.error,
              ),
              title: const Text('Notifications are disabled'),
              subtitle: const Text(
                'Android still requires a foreground-service notification. Allow notifications to see it in the notification drawer.',
              ),
              trailing: TextButton(
                onPressed: _requestNotificationPermission,
                child: const Text('Allow'),
              ),
            ),
          if (_autoStartSettings.bootMessage case final message?) ...[
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
              child: Text(
                message,
                style: theme.textTheme.bodySmall?.copyWith(
                  color: theme.colorScheme.error,
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  String _recoveryLabel(String value) => switch (value) {
    'healthy' => 'Healthy',
    'retrying' => 'Retrying',
    'retry_limit_reached' => 'Retry limit reached',
    'waiting_for_wifi' => 'Waiting for Wi-Fi',
    'wifi_recovery_disabled' => 'Wi-Fi recovery disabled',
    'starting' => 'Starting',
    'startup_failed' => 'Startup failed',
    'stop_failed' => 'Stop failed',
    'network_monitor_failed' => 'Network monitor unavailable',
    'stopping' => 'Stopping',
    _ => 'Idle',
  };
}

class _InfoRow extends StatelessWidget {
  const _InfoRow({required this.label, required this.value});

  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SizedBox(
          width: 74,
          child: Text(label, style: Theme.of(context).textTheme.bodyMedium),
        ),
        Expanded(
          child: SelectableText(
            value,
            style: Theme.of(context).textTheme.bodyMedium
                ?.copyWith(fontWeight: FontWeight.w600),
          ),
        ),
      ],
    );
  }
}
