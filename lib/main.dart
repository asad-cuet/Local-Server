import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:qr_flutter/qr_flutter.dart';

void main() {
  runApp(const DroidFileServerApp());
}

class DroidFileServerApp extends StatelessWidget {
  const DroidFileServerApp({super.key, this.serverControl});

  final ServerControl? serverControl;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'DroidFile Server',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF176B5B)),
        useMaterial3: true,
      ),
      home: ServerDashboard(
        serverControl: serverControl ?? const MethodChannelServerControl(),
      ),
    );
  }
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

abstract interface class ServerControl {
  Stream<ServerStatus> get statusUpdates;
  Future<ServerStatus> getServerStatus();
  Future<ServerStatus> startServer();
  Future<ServerStatus> stopServer();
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
}

class ServerDashboard extends StatefulWidget {
  const ServerDashboard({super.key, required this.serverControl});

  final ServerControl serverControl;

  @override
  State<ServerDashboard> createState() => _ServerDashboardState();
}

class _ServerDashboardState extends State<ServerDashboard> {
  late ServerStatus _status = const ServerStatus(status: 'stopped', port: 8080);
  StreamSubscription<ServerStatus>? _statusSubscription;
  bool _isBusy = false;

  @override
  void initState() {
    super.initState();
    _statusSubscription = widget.serverControl.statusUpdates.listen(
      _setStatus,
      onError: _showChannelError,
    );
    _refreshStatus();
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
