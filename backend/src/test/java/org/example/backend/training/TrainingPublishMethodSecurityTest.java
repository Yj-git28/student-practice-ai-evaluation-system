package org.example.backend.training;

import org.example.backend.config.DataScopeResolver;
import org.example.backend.security.LoginUser;
import org.example.backend.training.controller.TrainingController;
import org.example.backend.training.dto.TrainingSaveDTO;
import org.example.backend.training.service.TrainingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/**
 * 越权测试：验证 @PreAuthorize 真的拦住人。
 * 用真实的方法安全拦截器（不是 mock）。实训已合并为「新增即发布」：
 * 创建接口鉴权合并 training:add / training:publish，任一码即可创建；
 * 学生缺这两个码 → AccessDeniedException，由 SecurityConfig 的 accessDeniedHandler 映射为 HTTP 403。
 */
class TrainingPublishMethodSecurityTest {

    @Configuration
    @EnableMethodSecurity
    static class TestConfig {
        @Bean
        TrainingService trainingService() {
            return Mockito.mock(TrainingService.class);
        }

        @Bean
        DataScopeResolver dataScopeResolver() {
            return new DataScopeResolver();
        }

        @Bean
        JdbcClient jdbcClient() {
            return Mockito.mock(JdbcClient.class);
        }

        @Bean
        TrainingController trainingController(TrainingService service, DataScopeResolver resolver, JdbcClient jdbc) {
            return new TrainingController(service, resolver, jdbc);
        }
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("学生没有 training:add / training:publish → 调创建接口被拒（403）")
    void studentCannotCreate() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            TrainingController controller = ctx.getBean(TrainingController.class);
            LoginUser student = loginUser(9L, "STUDENT", "training:submit");
            authenticate(student);

            assertThatThrownBy(() -> controller.create(new TrainingSaveDTO(), student))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    @DisplayName("教师有 training:add → 创建成功（新增即发布），归属校验下沉到 Service")
    void teacherCanCreate() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            TrainingController controller = ctx.getBean(TrainingController.class);
            TrainingService service = ctx.getBean(TrainingService.class);
            LoginUser teacher = loginUser(5L, "TEACHER", "training:add", "training:list");
            authenticate(teacher);

            TrainingSaveDTO dto = new TrainingSaveDTO();
            dto.setTrainingName("Java Web 实训");
            controller.create(dto, teacher);

            verify(service).create(any(TrainingSaveDTO.class), Mockito.eq(teacher));
        }
    }

    @Test
    @DisplayName("教师可删除实训，归属校验下沉到 Service（学生仍被拒）")
    void teacherDeleteDelegatesOwnershipCheck() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            TrainingController controller = ctx.getBean(TrainingController.class);
            TrainingService service = ctx.getBean(TrainingService.class);
            LoginUser teacher = loginUser(5L, "TEACHER", "training:remove");
            authenticate(teacher);

            controller.delete(1L, teacher);

            verify(service).delete(1L, teacher);
        }
    }

    private LoginUser loginUser(Long userId, String roleCode, String... permissions) {
        LoginUser u = new LoginUser();
        u.setUserId(userId);
        u.setUsername("user" + userId);
        u.setRoleCode(roleCode);
        u.setRoles(Set.of(roleCode));
        u.setPermissions(Set.of(permissions));
        return u;
    }

    private void authenticate(LoginUser user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }
}
