import 'dart:math' as math;

enum AngleMode { degrees, radians }

class CalculatorExpression {
  const CalculatorExpression._();

  static bool isFileServerShortcut(String expression) =>
      expression == '723427000';

  static double evaluate(
    String expression, {
    AngleMode angleMode = AngleMode.degrees,
  }) {
    if (expression.trim().isEmpty) {
      throw const FormatException('Enter an expression.');
    }
    if (expression.length > 256) {
      throw const FormatException('Expression is too long.');
    }

    return _ExpressionParser(expression, angleMode).parse();
  }
}

enum _TokenType {
  number,
  identifier,
  plus,
  minus,
  multiply,
  divide,
  power,
  factorial,
  percent,
  leftParenthesis,
  rightParenthesis,
  end,
}

class _Token {
  const _Token(this.type, this.text);

  final _TokenType type;
  final String text;
}

class _ExpressionParser {
  _ExpressionParser(this.source, this.angleMode) : tokens = _tokenize(source);

  static const _maxDepth = 64;
  static const _functions = {
    'sin',
    'cos',
    'tan',
    'asin',
    'acos',
    'atan',
    'sqrt',
    'log',
    'ln',
  };
  static final _numberPattern = RegExp(
    r'^(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?',
  );

  final String source;
  final AngleMode angleMode;
  final List<_Token> tokens;
  int _position = 0;
  int _depth = 0;

  double parse() {
    final result = _parseAdditive();
    if (_peek.type != _TokenType.end) {
      _fail('Unexpected "${_peek.text}".');
    }
    return _finite(result);
  }

  _Token get _peek => tokens[_position];

  _Token _take() => tokens[_position++];

  bool _match(_TokenType type) {
    if (_peek.type != type) return false;
    _take();
    return true;
  }

  double _parseAdditive() {
    var value = _parseMultiplicative();
    while (true) {
      if (_match(_TokenType.plus)) {
        value += _parseMultiplicative();
      } else if (_match(_TokenType.minus)) {
        value -= _parseMultiplicative();
      } else {
        return _finite(value);
      }
    }
  }

  double _parseMultiplicative() {
    var value = _parseUnary();
    while (true) {
      if (_match(_TokenType.multiply)) {
        value *= _parseUnary();
      } else if (_match(_TokenType.divide)) {
        final divisor = _parseUnary();
        if (divisor == 0) _fail('Cannot divide by zero.');
        value /= divisor;
      } else if (_startsPrimary(_peek.type)) {
        value *= _parseUnary();
      } else {
        return _finite(value);
      }
    }
  }

  double _parseUnary() {
    if (_match(_TokenType.plus)) return _parseUnary();
    if (_match(_TokenType.minus)) return -_parseUnary();
    return _parsePower();
  }

  double _parsePower() {
    final value = _parsePostfix();
    if (!_match(_TokenType.power)) return value;
    return math.pow(value, _parseUnary()).toDouble();
  }

  double _parsePostfix() {
    var value = _parsePrimary();
    while (true) {
      if (_match(_TokenType.percent)) {
        value /= 100;
      } else if (_match(_TokenType.factorial)) {
        if (value < 0 || value > 170 || value != value.truncateToDouble()) {
          _fail('Factorial requires a whole number from 0 to 170.');
        }
        var result = 1.0;
        for (var factor = 2; factor <= value; factor++) {
          result *= factor;
        }
        value = result;
      } else {
        return _finite(value);
      }
    }
  }

  double _parsePrimary() {
    final token = _take();
    switch (token.type) {
      case _TokenType.number:
        return double.parse(token.text);
      case _TokenType.identifier:
        return _parseIdentifier(token.text);
      case _TokenType.leftParenthesis:
        _enterNestedExpression();
        final value = _parseAdditive();
        _leaveNestedExpression();
        if (!_match(_TokenType.rightParenthesis)) {
          _fail('Expected ")".');
        }
        return value;
      default:
        _fail('Expected a number or function.');
    }
  }

  double _parseIdentifier(String identifier) {
    switch (identifier) {
      case 'pi':
      case 'π':
        return math.pi;
      case 'e':
        return math.e;
      default:
        if (!_functions.contains(identifier)) {
          _fail('Unknown function or constant "$identifier".');
        }
    }

    if (!_match(_TokenType.leftParenthesis)) {
      _fail('Expected "(" after $identifier.');
    }
    _enterNestedExpression();
    final argument = _parseAdditive();
    _leaveNestedExpression();
    if (!_match(_TokenType.rightParenthesis)) _fail('Expected ")".');
    return _applyFunction(identifier, argument);
  }

  double _applyFunction(String name, double value) {
    final radians = angleMode == AngleMode.degrees
        ? value * math.pi / 180
        : value;
    switch (name) {
      case 'sin':
        return math.sin(radians);
      case 'cos':
        return math.cos(radians);
      case 'tan':
        return math.tan(radians);
      case 'asin':
        if (value < -1 || value > 1) _fail('asin input must be from -1 to 1.');
        return _fromRadians(math.asin(value));
      case 'acos':
        if (value < -1 || value > 1) _fail('acos input must be from -1 to 1.');
        return _fromRadians(math.acos(value));
      case 'atan':
        return _fromRadians(math.atan(value));
      case 'sqrt':
        if (value < 0) _fail('Square root requires a non-negative number.');
        return math.sqrt(value);
      case 'log':
        if (value <= 0) _fail('log input must be greater than zero.');
        return math.log(value) / math.ln10;
      case 'ln':
        if (value <= 0) _fail('ln input must be greater than zero.');
        return math.log(value);
      default:
        _fail('Unknown function "$name".');
    }
  }

  double _fromRadians(double value) => angleMode == AngleMode.degrees
      ? value * 180 / math.pi
      : value;

  void _enterNestedExpression() {
    _depth++;
    if (_depth > _maxDepth) _fail('Expression is nested too deeply.');
  }

  void _leaveNestedExpression() {
    _depth--;
  }

  bool _startsPrimary(_TokenType type) =>
      type == _TokenType.number ||
      type == _TokenType.identifier ||
      type == _TokenType.leftParenthesis;

  double _finite(double value) {
    if (!value.isFinite) _fail('Result is outside the supported range.');
    return value;
  }

  Never _fail(String message) => throw FormatException(message, source);

  static List<_Token> _tokenize(String source) {
    final tokens = <_Token>[];
    var index = 0;
    while (index < source.length) {
      final character = source[index];
      if (character.trim().isEmpty) {
        index++;
        continue;
      }
      if (_isDigit(character) || character == '.') {
        final match = _numberPattern.matchAsPrefix(source.substring(index));
        if (match == null) {
          throw FormatException('Invalid number.', source, index);
        }
        final text = match.group(0)!;
        tokens.add(_Token(_TokenType.number, text));
        index += text.length;
        continue;
      }
      if (_isLetter(character) || character == 'π') {
        final start = index++;
        while (index < source.length &&
            (_isLetter(source[index]) || source[index] == 'π')) {
          index++;
        }
        tokens.add(
          _Token(_TokenType.identifier, source.substring(start, index).toLowerCase()),
        );
        continue;
      }

      final type = switch (character) {
        '+' => _TokenType.plus,
        '-' || '−' => _TokenType.minus,
        '*' || '×' => _TokenType.multiply,
        '/' || '÷' => _TokenType.divide,
        '^' => _TokenType.power,
        '!' => _TokenType.factorial,
        '%' => _TokenType.percent,
        '(' => _TokenType.leftParenthesis,
        ')' => _TokenType.rightParenthesis,
        _ => null,
      };
      if (type == null) {
        throw FormatException('Unsupported character "$character".', source, index);
      }
      tokens.add(_Token(type, character));
      index++;
    }
    tokens.add(const _Token(_TokenType.end, ''));
    return tokens;
  }

  static bool _isDigit(String character) =>
      character.codeUnitAt(0) >= 48 && character.codeUnitAt(0) <= 57;

  static bool _isLetter(String character) {
    final code = character.codeUnitAt(0);
    return (code >= 65 && code <= 90) || (code >= 97 && code <= 122);
  }
}
