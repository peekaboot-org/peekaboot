package org.peekaboot.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class DashboardAccessTest {

    @Test
    void openPermitsExceptionDetail() {
        assertThat(DashboardAccess.open().permitsExceptionDetail(new MockHttpServletRequest()))
                .isTrue();
    }

    /** A custom rule written before the error page had its own question must keep narrowing what it narrowed. */
    @Test
    void aRuleThatNarrowsDebugDetailNarrowsExceptionDetail() {
        DashboardAccess narrowing = new DashboardAccess() {
            @Override
            public boolean admit(HttpServletRequest request, HttpServletResponse response) {
                return true;
            }

            @Override
            public boolean permitsDebugDetail(HttpServletRequest request) {
                return false;
            }
        };

        assertThat(narrowing.permitsExceptionDetail(new MockHttpServletRequest()))
                .isFalse();
    }
}
