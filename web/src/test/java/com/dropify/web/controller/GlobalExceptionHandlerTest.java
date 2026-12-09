package com.dropify.web.controller;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import com.dropify.common.exception.GlobalExceptionHandler;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @RestController
    static class TestController {

        @GetMapping("/test/business")
        public void business() {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }

        @PostMapping("/test/bind")
        public void bind(@Valid @RequestBody BindRequest body) {}

        @GetMapping("/test/mismatch")
        public void mismatch(@RequestParam("value") Integer value) {}

        @GetMapping("/test/exception")
        public void exception() {
            throw new RuntimeException("unexpected");
        }
    }

    static class BindRequest {
        @NotBlank(message = "이름은 필수입니다")
        private String name;
    }

    @Test
    @DisplayName("BusinessException은 ErrorCode의 HTTP 상태, 코드, 메시지를 반환한다")
    void handleBusinessException() throws Exception {
        mockMvc.perform(get("/test/business"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(ErrorCode.ORDER_NOT_FOUND.getCode()))
                .andExpect(jsonPath("$.message").value(ErrorCode.ORDER_NOT_FOUND.getMessage()));
    }

    @Test
    @DisplayName("BindException은 400과 INVALID_INPUT_VALUE 코드, 첫 번째 필드 에러 메시지를 반환한다")
    void handleBindException() throws Exception {
        mockMvc.perform(post("/test/bind")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_INPUT_VALUE.getCode()))
                .andExpect(jsonPath("$.message").value("이름은 필수입니다"));
    }

    @Test
    @DisplayName("MethodArgumentTypeMismatchException은 400과 올바르지 않은 값입니다 메시지를 반환한다")
    void handleMethodArgumentTypeMismatch() throws Exception {
        mockMvc.perform(get("/test/mismatch").param("value", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_INPUT_VALUE.getCode()))
                .andExpect(jsonPath("$.message").value("올바르지 않은 값입니다: 'abc'"));
    }

    @Test
    @DisplayName("처리되지 않은 예외는 500과 INTERNAL_SERVER_ERROR 코드를 반환한다")
    void handleException() throws Exception {
        mockMvc.perform(get("/test/exception"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(ErrorCode.INTERNAL_SERVER_ERROR.getCode()))
                .andExpect(jsonPath("$.message").value(ErrorCode.INTERNAL_SERVER_ERROR.getMessage()));
    }
}
