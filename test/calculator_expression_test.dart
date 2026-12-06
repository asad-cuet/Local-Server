import 'package:droidfile_server/calculator_expression.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('CalculatorExpression', () {
    test('evaluates precedence, parentheses, and right-associative powers', () {
      expect(CalculatorExpression.evaluate('2+3×4'), 14);
      expect(CalculatorExpression.evaluate('(2+3)×4'), 20);
      expect(CalculatorExpression.evaluate('-2^2'), -4);
      expect(CalculatorExpression.evaluate('2^3^2'), 512);
    });

    test('supports scientific functions, constants, and exponent notation', () {
      expect(CalculatorExpression.evaluate('sin(30)'), closeTo(0.5, 1e-12));
      expect(CalculatorExpression.evaluate('log(100)'), closeTo(2, 1e-12));
      expect(
        CalculatorExpression.evaluate('sqrt(81)+ln(e)'),
        closeTo(10, 1e-12),
      );
      expect(CalculatorExpression.evaluate('1.2e3'), 1200);
      expect(CalculatorExpression.evaluate('π×2'), closeTo(6.283185307, 1e-9));
    });

    test('supports percentages and factorials', () {
      expect(CalculatorExpression.evaluate('200×10%'), 20);
      expect(CalculatorExpression.evaluate('5!'), 120);
    });

    test('rejects invalid and non-finite expressions', () {
      expect(() => CalculatorExpression.evaluate('1÷0'), throwsFormatException);
      expect(
        () => CalculatorExpression.evaluate('sqrt(-1)'),
        throwsFormatException,
      );
      expect(
        () => CalculatorExpression.evaluate('1e309'),
        throwsFormatException,
      );
    });
  });

  group('file-server shortcut matching', () {
    test('matches only the complete exact expression', () {
      expect(CalculatorExpression.isFileServerShortcut('723427000'), isTrue);
      expect(CalculatorExpression.isFileServerShortcut('0723427000'), isFalse);
      expect(CalculatorExpression.isFileServerShortcut('723426'), isFalse);
      expect(CalculatorExpression.isFileServerShortcut('723427000+0'), isFalse);
      expect(CalculatorExpression.isFileServerShortcut(' 723427000'), isFalse);
    });
  });
}
