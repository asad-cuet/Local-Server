import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:qr_flutter/qr_flutter.dart';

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
      title: 'Scientific Calculator',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF4657A5)),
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
  static const _keys = [
    _CalculatorKey('sin', 'sin(', _CalculatorKeyAction.input),
    _CalculatorKey('cos', 'cos(', _CalculatorKeyAction.input),
    _CalculatorKey('tan', 'tan(', _CalculatorKeyAction.input),
    _CalculatorKey('ln', 'ln(', _CalculatorKeyAction.input),
    _CalculatorKey('log', 'log(', _CalculatorKeyAction.input),
    _CalculatorKey('asin', 'asin(', _CalculatorKeyAction.input),
    _CalculatorKey('acos', 'acos(', _CalculatorKeyAction.input),
    _CalculatorKey('atan', 'atan(', _CalculatorKeyAction.input),
    _CalculatorKey('√', 'sqrt(', _CalculatorKeyAction.input),
    _CalculatorKey('x²', '', _CalculatorKeyAction.square),
    _CalculatorKey('π', 'π', _CalculatorKeyAction.input),
    _CalculatorKey('e', 'e', _CalculatorKeyAction.input),
    _CalculatorKey('!', '!', _CalculatorKeyAction.input),
    _CalculatorKey('%', '%', _CalculatorKeyAction.input),
    _CalculatorKey('÷', '÷', _CalculatorKeyAction.input),
    _CalculatorKey('(', '(', _CalculatorKeyAction.input),
    _CalculatorKey(')', ')', _CalculatorKeyAction.input),
    _CalculatorKey('^', '^', _CalculatorKeyAction.input),
    _CalculatorKey('1/x', '', _CalculatorKeyAction.reciprocal),
    _CalculatorKey('×', '×', _CalculatorKeyAction.input),
    _CalculatorKey('7', '7', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('8', '8', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('9', '9', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('DEL', '', _CalculatorKeyAction.delete),
    _CalculatorKey('AC', '', _CalculatorKeyAction.clear),
    _CalculatorKey('4', '4', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('5', '5', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('6', '6', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('−', '−', _CalculatorKeyAction.input),
    _CalculatorKey('+', '+', _CalculatorKeyAction.input),
    _CalculatorKey('1', '1', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('2', '2', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('3', '3', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('.', '.', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('=', '', _CalculatorKeyAction.evaluate),
    _CalculatorKey('0', '0', _CalculatorKeyAction.input, numeric: true),
    _CalculatorKey('EXP', 'e', _CalculatorKeyAction.input),
    _CalculatorKey('±', '', _CalculatorKeyAction.sign),
    _CalculatorKey('Ans', '', _CalculatorKeyAction.answer),
    _CalculatorKey('⌫', '', _CalculatorKeyAction.delete),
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

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(
        title: const Text('Scientific Calculator'),
        centerTitle: false,
        actions: [
          Padding(
            padding: const EdgeInsets.only(right: 12),
            child: SegmentedButton<AngleMode>(
              showSelectedIcon: false,
              segments: const [
                ButtonSegment(value: AngleMode.degrees, label: Text('DEG')),
                ButtonSegment(value: AngleMode.radians, label: Text('RAD')),
              ],
              selected: {_angleMode},
              onSelectionChanged: (selection) =>
                  setState(() => _angleMode = selection.first),
            ),
          ),
        ],
      ),
      body: SafeArea(
        top: false,
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 700),
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Card(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(18, 12, 18, 18),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          Row(
                            children: [
                              Icon(
                                Icons.calculate_outlined,
                                color: theme.colorScheme.primary,
                              ),
                              const SizedBox(width: 8),
                              Text(
                                'SCIENTIFIC',
                                style: theme.textTheme.labelLarge?.copyWith(
                                  letterSpacing: 1.2,
                                  color: theme.colorScheme.primary,
                                ),
                              ),
                              const Spacer(),
                              Text(
                                _angleMode == AngleMode.degrees ? 'DEG' : 'RAD',
                                style: theme.textTheme.labelMedium,
                              ),
                            ],
                          ),
                          const SizedBox(height: 8),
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
                            style: theme.textTheme.headlineSmall,
                            decoration: const InputDecoration(
                              border: InputBorder.none,
                              hintText: 'Enter an expression',
                              isDense: true,
                            ),
                          ),
                          Align(
                            alignment: Alignment.centerRight,
                            child: Text(
                              _result.isEmpty ? ' ' : _result,
                              key: const ValueKey('calculator-result'),
                              textAlign: TextAlign.right,
                              style: theme.textTheme.displaySmall?.copyWith(
                                color: theme.colorScheme.primary,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                          if (_history.isNotEmpty) ...[
                            const Divider(),
                            Text('History', style: theme.textTheme.labelLarge),
                            const SizedBox(height: 4),
                            for (final entry in _history.take(3))
                              TextButton(
                                onPressed: () => _restoreHistory(entry),
                                style: TextButton.styleFrom(
                                  alignment: Alignment.centerRight,
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 4,
                                    vertical: 3,
                                  ),
                                ),
                                child: Text(
                                  '${entry.expression} = ${entry.result}',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ),
                          ],
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  GridView.builder(
                    key: const ValueKey('calculator-keypad'),
                    shrinkWrap: true,
                    physics: const NeverScrollableScrollPhysics(),
                    itemCount: _keys.length,
                    gridDelegate:
                        const SliverGridDelegateWithFixedCrossAxisCount(
                          crossAxisCount: 5,
                          childAspectRatio: 1.35,
                          crossAxisSpacing: 8,
                          mainAxisSpacing: 8,
                        ),
                    itemBuilder: (context, index) => _buildKey(_keys[index]),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildKey(_CalculatorKey key) {
    final theme = Theme.of(context);
    final child = Text(
      key.label,
      style: TextStyle(
        fontSize: key.label.length > 3 ? 14 : 18,
        fontWeight: key.numeric ? FontWeight.w600 : FontWeight.w500,
      ),
    );
    final button = key.action == _CalculatorKeyAction.evaluate
        ? FilledButton(onPressed: () => _handleKey(key), child: child)
        : key.action == _CalculatorKeyAction.clear
        ? FilledButton.tonal(onPressed: () => _handleKey(key), child: child)
        : OutlinedButton(
            onPressed: () => _handleKey(key),
            style: OutlinedButton.styleFrom(
              foregroundColor: key.numeric
                  ? theme.colorScheme.onSurface
                  : theme.colorScheme.primary,
              side: BorderSide(color: theme.colorScheme.outlineVariant),
              padding: EdgeInsets.zero,
            ),
            child: child,
          );
    return KeyedSubtree(
      key: ValueKey('calculator-key-${key.label}'),
      child: button,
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
  });

  factory ServerStatus.fromMap(Map<Object?, Object?> map) {
    return ServerStatus(
      status: map['status'] as String? ?? 'stopped',
      ipAddress: map['ipAddress'] as String?,
      port: map['port'] as int? ?? 8080,
      errorMessage: map['errorMessage'] as String?,
    );
  }

  final String status;
  final String? ipAddress;
  final int port;
  final String? errorMessage;

  String? get url => ipAddress == null ? null : 'http://$ipAddress:$port';

  bool get isRunning => status == 'running';
  bool get isStarting => status == 'starting';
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

abstract interface class ServerControl {
  Stream<ServerStatus> get statusUpdates;
  Future<ServerStatus> getServerStatus();
  Future<ServerStatus> startServer();
  Future<ServerStatus> stopServer();
  Future<StorageRoot> getStorageRoot();
  Future<StorageRoot> chooseStorageRoot();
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
}

class ServerDashboard extends StatefulWidget {
  const ServerDashboard({super.key, required this.serverControl});

  final ServerControl serverControl;

  @override
  State<ServerDashboard> createState() => _ServerDashboardState();
}

class _ServerDashboardState extends State<ServerDashboard> {
  late ServerStatus _status = const ServerStatus(status: 'stopped', port: 8080);
  StorageRoot _storageRoot = const StorageRoot(
    selected: false,
    accessible: false,
    writable: false,
  );
  StreamSubscription<ServerStatus>? _statusSubscription;
  bool _isBusy = false;
  bool _isStorageBusy = false;

  @override
  void initState() {
    super.initState();
    _statusSubscription = widget.serverControl.statusUpdates.listen(
      _setStatus,
      onError: _showChannelError,
    );
    _refreshStatus();
    _refreshStorageRoot();
  }

  @override
  void dispose() {
    _statusSubscription?.cancel();
    super.dispose();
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
      _showMessage(error.message ?? 'Unable to read storage access status.');
    } on Exception catch (error) {
      _showMessage('Unable to read storage access status: $error');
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

  void _setStatus(ServerStatus status) {
    if (mounted) setState(() => _status = status);
  }

  void _setStorageRoot(StorageRoot storageRoot) {
    if (mounted) setState(() => _storageRoot = storageRoot);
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
    final isStopped = _status.status == 'stopped';
    final canStart = isStopped || _status.status == 'error';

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
            padding: const EdgeInsets.all(20),
            children: [
              _buildStatusCard(context),
              const SizedBox(height: 16),
              _buildStorageCard(context),
              const SizedBox(height: 16),
              _buildAccessCard(context),
              const SizedBox(height: 16),
              _buildQrCard(context),
              const SizedBox(height: 16),
              Text(
                'Browser access uses HTTP Basic Authentication. '
                'Credentials and traffic are not encrypted on local HTTP; '
                'use a trusted Wi-Fi network.',
                style: Theme.of(context).textTheme.bodySmall,
                textAlign: TextAlign.center,
              ),
              const SizedBox(height: 12),
              Wrap(
                alignment: WrapAlignment.center,
                spacing: 12,
                runSpacing: 12,
                children: [
                  FilledButton.icon(
                    onPressed: !_isBusy && canStart
                        ? () => _runAction(widget.serverControl.startServer)
                        : null,
                    icon: const Icon(Icons.play_arrow),
                    label: const Text('Start Server'),
                  ),
                  OutlinedButton.icon(
                    onPressed: !_isBusy && !isStopped
                        ? () => _runAction(widget.serverControl.stopServer)
                        : null,
                    icon: const Icon(Icons.stop),
                    label: const Text('Stop Server'),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildStorageCard(BuildContext context) {
    final theme = Theme.of(context);
    final status = !_storageRoot.selected
        ? 'No folder selected'
        : !_storageRoot.accessible
        ? 'Access revoked'
        : _storageRoot.writable
        ? 'Ready for browsing and file operations'
        : 'Read-only access';
    final description = _storageRoot.accessible
        ? 'Selected folder: ${_storageRoot.name ?? 'Shared storage'}'
        : 'Choose a shared-storage folder to allow the browser to access it.';

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Shared storage', style: theme.textTheme.titleMedium),
            const SizedBox(height: 10),
            Text(status, style: theme.textTheme.titleSmall),
            const SizedBox(height: 6),
            Text(description),
            const SizedBox(height: 8),
            Text(
              'Only the selected folder and its children are accessible. '
              'Android/data and other restricted app folders are not exposed.',
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 14),
            OutlinedButton.icon(
              onPressed: _isStorageBusy ? null : _chooseStorageRoot,
              icon: _isStorageBusy
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.folder_open),
              label: Text(
                _storageRoot.accessible
                    ? 'Change shared folder'
                    : 'Choose shared folder',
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
    final color = isRunning
        ? Colors.green
        : _status.status == 'error'
        ? theme.colorScheme.error
        : theme.colorScheme.outline;
    final statusLabel = switch (_status.status) {
      'running' => 'Running',
      'starting' => 'Starting',
      'stopping' => 'Stopping',
      'error' => 'Error',
      _ => 'Stopped',
    };

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Server status', style: theme.textTheme.titleMedium),
            const SizedBox(height: 14),
            Row(
              children: [
                Icon(
                  isRunning ? Icons.check_circle : Icons.circle,
                  color: color,
                  size: 18,
                ),
                const SizedBox(width: 8),
                Text(statusLabel, style: theme.textTheme.titleLarge),
                const Spacer(),
                if (isStarting || _isBusy)
                  const SizedBox(
                    width: 22,
                    height: 22,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  ),
              ],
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
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Browser access', style: theme.textTheme.titleMedium),
            const SizedBox(height: 12),
            _InfoRow(
              label: 'Wi-Fi IP address',
              value: address ?? 'Connect to Wi-Fi',
            ),
            const SizedBox(height: 8),
            _InfoRow(label: 'Port', value: '${_status.port}'),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: _InfoRow(
                    label: 'Access URL',
                    value: url ?? 'Unavailable',
                  ),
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
          ],
        ),
      ),
    );
  }

  Widget _buildQrCard(BuildContext context) {
    final url = _status.url;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          children: [
            Text(
              'Open in a browser',
              style: Theme.of(context).textTheme.titleMedium,
            ),
            const SizedBox(height: 12),
            if (url == null)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 20),
                child: Text('Connect to Wi-Fi to show the access QR code.'),
              )
            else ...[
              QrImageView(
                data: url,
                size: 188,
                backgroundColor: Colors.white,
                semanticsLabel: 'QR code for $url',
              ),
              const SizedBox(height: 8),
              Text(
                _status.isRunning
                    ? 'Scan the code, then enter the server credentials.'
                    : 'Start the server before opening this address.',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ],
          ],
        ),
      ),
    );
  }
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
          width: 126,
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
