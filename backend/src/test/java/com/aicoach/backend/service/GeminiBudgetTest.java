package com.aicoach.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

class GeminiBudgetTest {
    @Test void sharedLimitAndReset() {
        var budget = new GeminiBudget();
        budget.configure(1);
        var today = LocalDate.now();
        budget.reserve(today);
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> budget.reserve(today)).getStatusCode().value());
        budget.reserve(today.plusDays(1));
        assertEquals(2, budget.calls.sum());
        assertEquals(413, assertThrows(ResponseStatusException.class,
                () -> budget.intercept(null, new byte[524289], null)).getStatusCode().value());
    }
}
