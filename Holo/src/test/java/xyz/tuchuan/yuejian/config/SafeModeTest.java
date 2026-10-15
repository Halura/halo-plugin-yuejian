package xyz.tuchuan.yuejian.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

/**
 * T10-②：安全模式开关的取值口径。
 *
 * <p>关键在最后一组：这是恢复演练的安全闸，**认不出的值必须按开启处理**——
 * 拼错时宁可冻住，也不能静默失效，更不能因 Spring 布尔转换失败把出站与状态查询炸成 500。
 */
class SafeModeTest {

    private static SafeMode withValue(String raw) {
        Environment environment = mock(Environment.class);
        when(environment.getProperty(SafeMode.PROPERTY)).thenReturn(raw);
        return new SafeMode(environment);
    }

    @Test
    @DisplayName("属性未设置/空白 → 关闭（正常生产即如此）")
    void absentOrBlankMeansDisabled() {
        assertThat(withValue(null).enabled()).isFalse();
        assertThat(withValue("").enabled()).isFalse();
        assertThat(withValue("   ").enabled()).isFalse();
    }

    @Test
    @DisplayName("明确真值 → 开启")
    void explicitTruthyValuesEnable() {
        for (String raw : new String[] {"true", "TRUE", " on ", "yes", "1"}) {
            assertThat(withValue(raw).enabled()).as("值=%s", raw).isTrue();
        }
    }

    @Test
    @DisplayName("明确假值 → 关闭")
    void explicitFalsyValuesDisable() {
        for (String raw : new String[] {"false", "FALSE", "off", "no", "0"}) {
            assertThat(withValue(raw).enabled()).as("值=%s", raw).isFalse();
        }
    }

    @Test
    @DisplayName("认不出的值 → 按最保守方式开启（不静默失效、也不抛异常）")
    void unrecognizedValueFailsClosed() {
        for (String raw : new String[] {"yuejian", "ture", "2", "-1", "maybe", "真"}) {
            assertThat(withValue(raw).enabled()).as("值=%s", raw).isTrue();
        }
    }
}
