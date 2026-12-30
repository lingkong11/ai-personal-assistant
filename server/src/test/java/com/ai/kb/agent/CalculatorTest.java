package com.ai.kb.agent;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CalculatorTest {

    @Test
    void 运算优先级与括号() {
        assertEquals(new BigDecimal("7"), Calculator.evaluate("1+2*3"));
        assertEquals(new BigDecimal("9"), Calculator.evaluate("(1+2)*3"));
        assertEquals(new BigDecimal("14"), Calculator.evaluate("2+3*4"));
    }

    @Test
    void 小数与除法() {
        assertEquals(new BigDecimal("2.5"), Calculator.evaluate("10/4"));
        assertEquals(new BigDecimal("0.3"), Calculator.evaluate("0.1+0.2"));
    }

    @Test
    void 负数与一元符号() {
        assertEquals(new BigDecimal("-3"), Calculator.evaluate("-5+2"));
        assertEquals(new BigDecimal("5"), Calculator.evaluate("--5"));
        assertEquals(new BigDecimal("3"), Calculator.evaluate("10-3-4"));
    }

    @Test
    void 支持中文全角符号() {
        assertEquals(new BigDecimal("6"), Calculator.evaluate("2×3"));
        assertEquals(new BigDecimal("2"), Calculator.evaluate("（4+2）÷3"));
    }

    @Test
    void 整数结果去掉无意义小数位() {
        assertEquals("8", Calculator.evaluate("4*2").toPlainString());
    }

    @Test
    void 除零抛异常() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Calculator.evaluate("1/0"));
        assertEquals("除数不能为 0", e.getMessage());
    }

    @Test
    void 非法表达式抛异常() {
        assertThrows(IllegalArgumentException.class, () -> Calculator.evaluate(""));
        assertThrows(IllegalArgumentException.class, () -> Calculator.evaluate("2+"));
        assertThrows(IllegalArgumentException.class, () -> Calculator.evaluate("(1+2"));
        assertThrows(IllegalArgumentException.class, () -> Calculator.evaluate("2a+1"));
    }
}
