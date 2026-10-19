package com.sky.observability;

import com.sky.exception.UserNotLoginException;
import com.sky.exception.AccountNotFoundException;
import com.sky.exception.PasswordErrorException;
import com.sky.auth.internal.application.EmployeeServiceImpl;
import com.sky.auth.internal.application.LoginAttemptService;
import com.sky.auth.internal.persistence.EmployeeMapper;
import com.sky.dto.EmployeeLoginDTO;
import com.sky.entity.Employee;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ModelAttribute;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import com.sky.handler.GlobalExceptionHandler;
import com.sky.result.ErrorResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.ConstraintViolationException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TraceAndErrorTest {
    @AfterEach void clear() { MDC.clear(); }

    @Test
    void acceptsValidTraceAndReturnsItInResponseHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TraceIdFilter.HEADER, "client-trace_123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new TraceIdFilter().doFilter(request, response, new MockFilterChain());
        assertThat(response.getHeader(TraceIdFilter.HEADER)).isEqualTo("client-trace_123");
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    void rejectsMalformedTraceAndDoesNotLeakMdcAcrossReusedThread() throws Exception {
        TraceIdFilter filter = new TraceIdFilter();
        MockHttpServletResponse first = invoke(filter, "bad trace\r\nforged");
        MockHttpServletResponse second = invoke(filter, null);
        assertThat(first.getHeader(TraceIdFilter.HEADER)).matches("[0-9a-f-]{36}");
        assertThat(second.getHeader(TraceIdFilter.HEADER)).matches("[0-9a-f-]{36}")
                .isNotEqualTo(first.getHeader(TraceIdFilter.HEADER));
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void responseHeaderErrorBodyAndLogUseTheSameTrace() throws Exception {
        TraceIdFilter filter = new TraceIdFilter();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<ErrorResponse> error = new AtomicReference<>();
        AtomicReference<String> loggedTrace = new AtomicReference<>();
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            filter.doFilter(request, response, (servletRequest, servletResponse) -> {
                error.set(new GlobalExceptionHandler().system(new RuntimeException("boom")).getBody());
                loggedTrace.set(appender.list.get(0).getMDCPropertyMap().get("traceId"));
            });
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(response.getHeader(TraceIdFilter.HEADER)).isEqualTo(error.get().getTraceId())
                .isEqualTo(loggedTrace.get());
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void errorsUseStableCodesAndCurrentTrace() {
        MDC.put("traceId", "trace-errors-1");
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        assertError(handler.validation(new ConstraintViolationException(Collections.emptySet())), "VALIDATION_ERROR");
        assertError(handler.authentication(new UserNotLoginException("not logged in")), "AUTHENTICATION_ERROR");
        assertError(handler.permission(new SecurityException("denied")), "PERMISSION_DENIED");
        assertError(handler.conflict(new DataIntegrityViolationException("duplicate")), "CONFLICT");
        assertError(handler.system(new RuntimeException("boom")), "SYSTEM_ERROR");
    }

    @Test
    void authenticationFailureUsesHttp401AndNewErrorSchema() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuthenticationProbeController())
                .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new TraceIdFilter()).build();
        mvc.perform(get("/auth-probe").header(TraceIdFilter.HEADER, "client-trace-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(TraceIdFilter.HEADER, "client-trace-401"))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_ERROR"))
                .andExpect(jsonPath("$.traceId").value("client-trace-401"));
    }

    @Test
    void employeeCredentialFailuresHaveIdenticalExternalResponses() throws Exception {
        EmployeeMapper mapper = mock(EmployeeMapper.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        LoginAttemptService attempts = mock(LoginAttemptService.class);
        EmployeeServiceImpl service = new EmployeeServiceImpl();
        ReflectionTestUtils.setField(service, "employeeMapper", mapper);
        ReflectionTestUtils.setField(service, "passwordEncoder", encoder);
        ReflectionTestUtils.setField(service, "loginAttemptService", attempts);
        when(mapper.getByUsername("existing")).thenReturn(Employee.builder().password("hash").status(1).build());
        EmployeeLoginDTO missing = new EmployeeLoginDTO(); missing.setUsername("missing"); missing.setPassword("wrong");
        EmployeeLoginDTO wrong = new EmployeeLoginDTO(); wrong.setUsername("existing"); wrong.setPassword("wrong");
        assertThrows(AccountNotFoundException.class, () -> service.login(missing));
        assertThrows(PasswordErrorException.class, () -> service.login(wrong));
        clearInvocations(attempts);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new CredentialProbeController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new TraceIdFilter()).build();
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start(); logger.addAppender(appender);
        try {
            for (String username : new String[]{"missing", "existing"}) {
                mvc.perform(get("/credential-probe").param("username", username).header(TraceIdFilter.HEADER, "credential-trace"))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("code").value("AUTHENTICATION_ERROR"))
                        .andExpect(jsonPath("message").value("登录失败"))
                        .andExpect(jsonPath("traceId").value("credential-trace"));
                verify(attempts).checkLocked(username);
                verify(attempts).recordFailure(username);
            }
            assertThat(appender.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .anyMatch(message -> message.contains("AccountNotFoundException"))
                    .anyMatch(message -> message.contains("PasswordErrorException"));
            assertThat(appender.list).allSatisfy(event -> assertThat(event.getMDCPropertyMap().get("traceId")).isEqualTo("credential-trace"));
        } finally { logger.detachAppender(appender); }
        verify(attempts, never()).clearFailure(anyString());
    }

    @RestController
    static class CredentialProbeController {
        private final EmployeeServiceImpl employees;
        CredentialProbeController(EmployeeServiceImpl employees) { this.employees = employees; }
        @GetMapping("/credential-probe")
        void login(@RequestParam String username) {
            EmployeeLoginDTO dto = new EmployeeLoginDTO(); dto.setUsername(username); dto.setPassword("wrong");
            employees.login(dto);
        }
    }

    @Test
    void mvcClientFailuresReturnValidation400WithTrace() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BindingProbeController())
                .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new TraceIdFilter()).build();
        for (org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request :
                new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[]{
                        get("/binding-probe"), get("/binding-probe").param("count", "internal-invalid-number"),
                        get("/model-probe").param("count", "internal-invalid-number"),
                        post("/body-probe").contentType("application/json").content("{internal-malformed")}) {
            String response = mvc.perform(request.header(TraceIdFilter.HEADER, "binding-trace"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("traceId").value("binding-trace"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(response).doesNotContain("internal-", "Exception", "java.lang");
        }
        mvc.perform(get("/system-probe").header(TraceIdFilter.HEADER, "system-trace"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("code").value("SYSTEM_ERROR"))
                .andExpect(jsonPath("traceId").value("system-trace"));
    }

    @RestController
    static class BindingProbeController {
        @GetMapping("/binding-probe") void required(@RequestParam Integer count) { }
        @GetMapping("/model-probe") void model(@ModelAttribute BindingInput input) { }
        @PostMapping("/body-probe") void body(@RequestBody BindingInput input) { }
        @GetMapping("/system-probe") void system() { throw new IllegalStateException("internal-server-details"); }
    }
    public static class BindingInput {
        private Integer count;
        public Integer getCount() { return count; }
        public void setCount(Integer count) { this.count = count; }
    }

    @RestController
    static class AuthenticationProbeController {
        @GetMapping("/auth-probe")
        void fail() {
            throw new UserNotLoginException("login required");
        }
    }

    @Test
    void eventContextUsesOnlyAllowlistedValuesAndRestoresCallerContext() {
        MDC.put("traceId", "request-trace");
        try (MdcContext ignored = MdcContext.open(java.util.Map.of(
                "eventId", "event-1", "correlationId", "correlation-1", "orderId", 42L,
                "payload", "secret-payload"))) {
            assertThat(MDC.get("traceId")).isEqualTo("request-trace");
            assertThat(MDC.get("eventId")).isEqualTo("event-1");
            assertThat(MDC.get("correlationId")).isEqualTo("correlation-1");
            assertThat(MDC.get("orderId")).isEqualTo("42");
            assertThat(MDC.get("payload")).isNull();
        }
        assertThat(MDC.get("traceId")).isEqualTo("request-trace");
    }

    @Test
    void unsafeAsyncIdentifiersCannotForgeReadableLogContext() {
        try (MdcContext ignored = MdcContext.open(java.util.Map.of(
                "eventId", "event-1\r\nFORGED", "correlationId", "correlation-1\nFORGED",
                "orderId", "42\rFORGED"))) {
            assertThat(MDC.get("eventId")).doesNotContain("\r", "\n", "FORGED");
            assertThat(MDC.get("correlationId")).doesNotContain("\r", "\n", "FORGED");
            assertThat(MDC.get("orderId")).doesNotContain("\r", "\n", "FORGED");
        }
    }

    private MockHttpServletResponse invoke(TraceIdFilter filter, String trace) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (trace != null) request.addHeader(TraceIdFilter.HEADER, trace);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private void assertError(ResponseEntity<ErrorResponse> response, String code) {
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(code);
        assertThat(response.getBody().getTraceId()).isEqualTo("trace-errors-1");
    }
}
