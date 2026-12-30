package com.ai.kb.agent;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * 安全的四则运算求值器（递归下降），供 Agent 的 calculate 工具使用。
 *
 * 支持：+ - * / ( )、小数、一元正负号；不支持变量 / 函数 / 乘方。
 * 不使用任何脚本引擎，避免表达式注入。
 */
public final class Calculator {

    private Calculator() {}

    public static BigDecimal evaluate(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("表达式不能为空");
        }
        String normalized = expression.replace("×", "*").replace("÷", "/")
                .replace("（", "(").replace("）", ")").replace(" ", "");
        Parser parser = new Parser(normalized);
        BigDecimal result = parser.parseExpression();
        if (!parser.atEnd()) {
            throw new IllegalArgumentException("表达式包含无法识别的内容: " + normalized);
        }
        BigDecimal stripped = result.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.UNNECESSARY) : stripped;
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        boolean atEnd() {
            return pos >= s.length();
        }

        BigDecimal parseExpression() {
            BigDecimal value = parseTerm();
            while (!atEnd() && (peek() == '+' || peek() == '-')) {
                char op = s.charAt(pos++);
                BigDecimal rhs = parseTerm();
                value = op == '+' ? value.add(rhs) : value.subtract(rhs);
            }
            return value;
        }

        BigDecimal parseTerm() {
            BigDecimal value = parseFactor();
            while (!atEnd() && (peek() == '*' || peek() == '/')) {
                char op = s.charAt(pos++);
                BigDecimal rhs = parseFactor();
                if (op == '*') {
                    value = value.multiply(rhs);
                } else {
                    if (rhs.signum() == 0) {
                        throw new IllegalArgumentException("除数不能为 0");
                    }
                    value = value.divide(rhs, MathContext.DECIMAL64);
                }
            }
            return value;
        }

        BigDecimal parseFactor() {
            if (atEnd()) {
                throw new IllegalArgumentException("表达式不完整");
            }
            char c = peek();
            if (c == '+') {
                pos++;
                return parseFactor();
            }
            if (c == '-') {
                pos++;
                return parseFactor().negate();
            }
            if (c == '(') {
                pos++;
                BigDecimal value = parseExpression();
                if (atEnd() || peek() != ')') {
                    throw new IllegalArgumentException("括号不匹配");
                }
                pos++;
                return value;
            }
            return parseNumber();
        }

        BigDecimal parseNumber() {
            int start = pos;
            while (!atEnd() && (Character.isDigit(peek()) || peek() == '.')) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("无效字符: " + peek());
            }
            try {
                return new BigDecimal(s.substring(start, pos));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("无效数字: " + s.substring(start, pos));
            }
        }

        private char peek() {
            return s.charAt(pos);
        }
    }
}
