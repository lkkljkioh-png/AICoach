package com.aicoach.backend.controller;

import com.aicoach.backend.service.*;
import com.aicoach.backend.service.AIRateLimitService.Feature;
import com.aicoach.backend.service.AuthService.UserResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.mock.web.MockHttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AIRateLimitIntegrationTest {

        private AIRateLimitService limiter;

        private AILearningCoachService coachService;

        private AIProblemGenerationService generationService;
        private AIProblemStorageService storageService;

        private AuthService authService;

        private LearningService learningService;
        private PersonalizedProblemService personalizedService;

        private MockMvc coachMvc;
        private MockMvc adminMvc;
        private MockMvc personalMvc;

        private MockHttpSession session;

        private static final Long USER_ID = 1L;

        @BeforeEach
        void setUp() {

                limiter = new AIRateLimitService();

                coachService = mock(AILearningCoachService.class);

                generationService = mock(AIProblemGenerationService.class);

                storageService = mock(AIProblemStorageService.class);

                authService = mock(AuthService.class);
                when(authService.isAdmin(USER_ID))
                                .thenReturn(true);

                learningService = mock(LearningService.class);

                personalizedService = mock(PersonalizedProblemService.class);

                session = new MockHttpSession();

                session.setAttribute("USER_ID", USER_ID);

                // AI 학습 코치 Controller
                AILearningCoachController coachController = new AILearningCoachController(
                                coachService,
                                limiter);

                coachMvc = MockMvcBuilders
                                .standaloneSetup(coachController)
                                .build();

                // 관리자 Controller
                AIProblemGenerationController adminController = new AIProblemGenerationController(
                                generationService,
                                storageService,
                                limiter);

                AuthService.UserResponse admin = mock(AuthService.UserResponse.class);

                when(admin.email())
                                .thenReturn("qa-admin@example.com");

                when(authService.getUser(USER_ID))
                                .thenReturn(admin);

                adminMvc = MockMvcBuilders
                                .standaloneSetup(adminController)
                                .addInterceptors(new com.aicoach.backend.security.AdminAccessInterceptor(authService))
                                .build();

                // 개인 맞춤 문제 Controller
                PersonalizedProblemController personalController = new PersonalizedProblemController(
                                learningService,
                                generationService,
                                personalizedService,
                                limiter);

                personalMvc = MockMvcBuilders
                                .standaloneSetup(personalController)
                                .build();
        }

        private void exhaust(
                        AIRateLimitService.Feature feature) {

                for (int i = 0; i < feature.getMinuteLimit(); i++) {

                        limiter.checkAndConsume(
                                        USER_ID,
                                        feature);
                }
        }

        // =====================================
        // AI 학습 코치
        // =====================================

        @Test
        void coachLimitReturns429() throws Exception {

                exhaust(
                                AIRateLimitService.Feature.LEARNING_COACH);

                coachMvc.perform(
                                post("/api/learning/ai-coach")
                                                .session(session))
                                .andExpect(
                                                status().isTooManyRequests());

                verifyNoInteractions(coachService);
        }

        @Test
        void coachRequiresLogin() throws Exception {

                coachMvc.perform(
                                post("/api/learning/ai-coach"))
                                .andExpect(status().isUnauthorized());

                verifyNoInteractions(coachService);
        }

        @Test
        void coachLatestNotRateLimited() throws Exception {

                exhaust(
                                AIRateLimitService.Feature.LEARNING_COACH);

                when(coachService.getLatestPlan(USER_ID))
                                .thenReturn(java.util.Optional.empty());

                coachMvc.perform(
                                get("/api/learning/ai-coach/latest")
                                                .session(session))
                                .andExpect(status().isNoContent());

                verify(coachService)
                                .getLatestPlan(USER_ID);
        }

        // =====================================
        // 관리자 AI 문제 생성
        // =====================================

        @Test
        void adminLimitReturns429() throws Exception {

                exhaust(
                                AIRateLimitService.Feature.ADMIN_PROBLEM);

                adminMvc.perform(
                                post("/api/admin/problems/generate")
                                                .session(session)
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(
                                                status().isTooManyRequests());

                verifyNoInteractions(generationService);
        }

        @Test
        void adminGenerationRequiresLogin()
                        throws Exception {

                adminMvc.perform(
                                post("/api/admin/problems/generate")
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(status().isUnauthorized());

                verifyNoInteractions(generationService);
        }

        @Test
        void normalUserCannotGenerateAdminProblem()
                        throws Exception {

                when(authService.isAdmin(USER_ID))
                                .thenReturn(false);

                adminMvc.perform(
                                post("/api/admin/problems/generate")
                                                .session(session)
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(status().isForbidden());

                verifyNoInteractions(generationService);
        }

        @Test
        void adminAccessNotRateLimited()
                        throws Exception {

                exhaust(
                                AIRateLimitService.Feature.ADMIN_PROBLEM);

                adminMvc.perform(
                                get("/api/admin/problems/access")
                                                .session(session))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.admin").value(true));

                verifyNoInteractions(generationService);
        }

        // =====================================
        // 개인 맞춤 문제
        // =====================================

        @Test
        void personalGenerationLimitReturns429()
                        throws Exception {

                exhaust(
                                AIRateLimitService.Feature.PERSONAL_PROBLEM);

                personalMvc.perform(
                                post("/api/learning/personalized-problems/generate")
                                                .session(session)
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "mode": "MANUAL",
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(
                                                status().isTooManyRequests());

                verifyNoInteractions(generationService);
        }

        @Test
        void personalGenerationRequiresLogin()
                        throws Exception {

                personalMvc.perform(
                                post("/api/learning/personalized-problems/generate")
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "mode": "MANUAL",
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(status().isUnauthorized());

                verifyNoInteractions(generationService);
        }

        @Test
        void invalidPersonalRequestReturns400()
                        throws Exception {

                personalMvc.perform(
                                post("/api/learning/personalized-problems/generate")
                                                .session(session)
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "mode": "INVALID"
                                                                }
                                                                """))
                                .andExpect(status().isBadRequest());

                verifyNoInteractions(generationService);
        }

        @Test
        void personalStorageQuotaCheckedBeforeGeneration()
                        throws Exception {

                doThrow(
                                new ResponseStatusException(
                                                HttpStatus.CONFLICT,
                                                "저장 한도 초과"))
                                .when(personalizedService)
                                .checkProblemLimit(USER_ID);

                personalMvc.perform(
                                post("/api/learning/personalized-problems/generate")
                                                .session(session)
                                                .contentType(MediaType.APPLICATION_JSON)
                                                .content("""
                                                                {
                                                                    "mode": "MANUAL",
                                                                    "level": "EASY",
                                                                    "category": "구현"
                                                                }
                                                                """))
                                .andExpect(status().isConflict());

                verifyNoInteractions(generationService);
        }
}