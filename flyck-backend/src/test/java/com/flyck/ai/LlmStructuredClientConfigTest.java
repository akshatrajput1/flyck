package com.flyck.ai;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.ai.dto.AiCommerceDtos.GoalPlan;
import com.flyck.ai.service.LlmStructuredClient;

class LlmStructuredClientConfigTest {

    @Test
    void localBudgetParserReadsRupeeSymbolBeforeAmount() {
        LlmStructuredClient client = new LlmStructuredClient("", "");

        GoalPlan plan = client.parseGoalLocally("3 days veg high protein under ₹500");

        assertThat(plan.days()).isEqualTo(3);
        assertThat(plan.dietaryPreference()).isEqualTo("VEG");
        assertThat(plan.maxBudgetInr()).isEqualByComparingTo(new BigDecimal("500"));
        assertThat(plan.rawGoal()).contains("₹500");
    }

    @Test
    void geminiModelDefaultsToNonDeprecatedFlashLiteAndIsConfigurable() {
        LlmStructuredClient defaults = new LlmStructuredClient("", "");
        LlmStructuredClient overridden = new LlmStructuredClient("", null, null, "gemini-custom-test");
        LlmStructuredClient blankOverride = new LlmStructuredClient("", "", "", "   ");

        assertThat(LlmStructuredClient.DEFAULT_GEMINI_MODEL).isEqualTo("gemini-3.5-flash-lite");
        assertThat(ReflectionTestUtils.getField(defaults, "geminiModel")).isEqualTo("gemini-3.5-flash-lite");
        assertThat(ReflectionTestUtils.getField(overridden, "geminiModel")).isEqualTo("gemini-custom-test");
        assertThat(ReflectionTestUtils.getField(blankOverride, "geminiModel"))
                .isEqualTo(LlmStructuredClient.DEFAULT_GEMINI_MODEL);
    }
}
