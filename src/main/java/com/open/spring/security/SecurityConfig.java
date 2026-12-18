package com.open.spring.security;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RegexRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import jakarta.servlet.http.HttpServletResponse;


/*
 * THIS FILE IS IMPORTANT
 * 
 * API Security Configuration
 * 
 * This file configures security for all API endpoints (/api/**) and the JWT authentication endpoint (/authenticate).
 * It uses JWT token-based authentication with stateless sessions.
 * 
 * Key Configuration:
 * - Order(1): This filter chain is processed FIRST before MvcSecurityConfig
 * - Security Matcher: Only handles requests to /api/** and /authenticate
 * - Authentication: Uses JWT tokens via JwtRequestFilter
 * - CSRF: Disabled (standard for stateless JWT APIs)
 * - CORS: Enabled with custom headers for cross-origin requests
 * - Rate Limiting: Applied via RateLimitFilter to prevent abuse
 * 
 * Endpoint Access Levels:
 * - permitAll(): Anyone can access (e.g., /authenticate, /api/person/create)
 * - hasAnyAuthority(...): Requires one of the specified roles (e.g., /api/people/**)
 * - hasAuthority("ROLE_ADMIN"): Requires admin role (e.g., DELETE /api/person/**)
 * - hasAnyAuthority(...): Requires one of the specified roles (e.g., /api/synergy/**)
 * 
 * IMPORTANT: 
 * - Keep authentication + account creation endpoints permitAll()
 * - For MVC endpoint security (form-based login), see MvcSecurityConfig.java
 * 
 * Filter Chain Order:
 * 1. JwtRequestFilter - JWT token validation
 * 2. RateLimitFilter - Rate limiting (per user when logged in, per IP otherwise)
 * 3. Standard Spring Security filters
 */

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Autowired
    private JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;

    @Autowired
    private JwtRequestFilter jwtRequestFilter;

    @Autowired
    private RateLimitFilter rateLimitFilter;

    @Bean
    @Order(1)
    public SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {

        http
            .securityMatcher(new OrRequestMatcher(
                new RegexRequestMatcher("^/api(?:/.*)?$", null),
                new RegexRequestMatcher("^/authenticate$", null)
            ))
                
                .cors(Customizer.withDefaults())

                // JWT related configuration
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // STATELESS stops Spring storing a SecurityContext, but it does not stop the
                // request cache from creating a session to remember "where the user was going".
                // On an API chain there is nowhere to go back to, so disable it outright.
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth

                        // ========== AUTHENTICATION & USER MANAGEMENT ==========
                        // Public endpoint - no authentication required, supports user login
                        .requestMatchers(HttpMethod.OPTIONS, "/api/**", "/authenticate", "/run/**").permitAll()  // Allow only relevant CORS preflight requests
                        .requestMatchers("/authenticate").permitAll()
                        .requestMatchers(HttpMethod.POST, "/authenticate").permitAll() // allow POST on auth
                        // Logout only expires the caller's own cookies. It must work with an expired
                        // or invalid token, or a stale jwt cookie can never be cleared.
                        .requestMatchers(HttpMethod.POST, "/api/logout").permitAll()
                        // Admin-only writes are listed FIRST: rules are first-match-wins, and a
                        // method-less permitAll on /api/person/create would otherwise also permit
                        // DELETE and PUT on that path, shadowing the ROLE_ADMIN rules below.
                        // Capstone mentoring comes first so a mentor's own PUT and DELETE are not caught by
                        // the Admin-only rules below. Only these paths change; the public read is names only.
                        .requestMatchers(HttpMethod.GET, "/api/person/capstones/mentors").permitAll()
                        .requestMatchers("/api/person/capstones", "/api/person/capstones/**").hasAuthority("ROLE_MENTOR")
                        .requestMatchers(HttpMethod.DELETE, "/api/person/**").hasAuthority("ROLE_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/person/**").hasAuthority("ROLE_ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/person/create").permitAll()
                        // updated so that it takes auth to actually hit endpoint
                        .requestMatchers("/api/scraper/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Personal connections and Gist creation require the caller's login.
                        .requestMatchers("/api/gist-connection", "/api/gist-connection/").authenticated()
                        // Lesson Builder files use the caller's own GitHub connection.
                        .requestMatchers("/api/lesson-files", "/api/lesson-files/**").authenticated()
                        .requestMatchers("/api/ai-connections", "/api/ai-connections/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/grades/create-gist").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/grades/create-gist/").authenticated()
                        // Gist reading stays public; an unlisted URL is
                        //    already shareable, so reading one adds no exposure)
                        .requestMatchers(HttpMethod.GET, "/api/grades/read-gist/**").permitAll()
                        // (DELETE/PUT /api/person/** are declared above, ahead of the create permit.)
                        .requestMatchers(HttpMethod.GET, "/api/person/uid/**").permitAll()
                        // Face biometric data:
                        //   GET /faces  - teacher/admin only (scanner feed)
                        //   POST /register - any authenticated user (self-service face enrollment)
                        .requestMatchers(HttpMethod.GET, "/api/face/faces").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/face/register").hasAnyAuthority("ROLE_USER", "ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/face/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
						.requestMatchers("/api/people/bulk/**").hasAnyAuthority("ROLE_ADMIN")

                        // All other /api/person/** and /api/people/** operations handled by default rule
                        // ======================================================

                        // ========== API ENDPOINTS (REQUIRE AT LEAST USER) ==========
                        // Previously public endpoints now require authenticated roles
                        .requestMatchers("/api/jokes/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Pause Menu: reading is public; saving a score needs a signed-in account; deleting is Admin only
                        .requestMatchers(HttpMethod.POST,
                                "/api/pausemenu/score", "/api/pausemenu/score/",
                                "/api/pausemenu/score/save", "/api/pausemenu/score/save/",
                                "/api/pausemenu/score/start", "/api/pausemenu/score/start/",
                                "/api/pausemenu/score/progress", "/api/pausemenu/score/progress/",
                                "/api/pausemenu/score/complete", "/api/pausemenu/score/complete/",
                                "/api/pausemenu/score/api/gamer/score", "/api/pausemenu/score/api/gamer/score/").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/pausemenu/**").hasAuthority("ROLE_ADMIN")
                        .requestMatchers("/api/pausemenu/**").permitAll()
                        // Leaderboard should be public - displays scores without authentication
                        .requestMatchers("/api/leaderboard/**").permitAll()
                        // Frontend calls gamer score endpoint; make it public
                        .requestMatchers("/api/gamer/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // ==========================================
                        .requestMatchers("/api/exports/**").hasAuthority("ROLE_ADMIN")
                        .requestMatchers("/api/imports/**").hasAuthority("ROLE_ADMIN")
                        
                        .requestMatchers("/api/content/**").hasAnyAuthority("ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/collections/**").hasAnyAuthority("ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/events/**").hasAnyAuthority("ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        // ========== SYNERGY (ROLE-BASED ACCESS, Legacy system) ==========
                        // Specific endpoint with student/teacher/admin access
                        .requestMatchers(HttpMethod.POST, "/api/synergy/grades/requests").hasAnyAuthority("ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/synergy/saigai/").hasAnyAuthority("ROLE_STUDENT", "ROLE_TEACHER", "ROLE_ADMIN")
                        // Teacher and admin access for other POST operations
                        .requestMatchers(HttpMethod.POST, "/api/synergy/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        // AI preferences endpoints require authenticated roles
                        .requestMatchers(HttpMethod.POST, "/api/upai").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers(HttpMethod.GET, "/api/upai/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // ← GEMINI FRQ GRADING - authenticated role access
                        .requestMatchers(HttpMethod.POST, "/api/gemini-frq/grade").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers(HttpMethod.POST, "/api/gemini-frq/grade/").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers(HttpMethod.GET, "/api/gemini-frq/grade/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Admin access for certificates + quests
                        .requestMatchers(HttpMethod.POST, "/api/quests/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/quests/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/quests/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        

                        .requestMatchers(HttpMethod.POST, "/api/certificates/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/certificates/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/certificates/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/user-certificates/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/user-certificates/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        // =================================================

                        // ========== LEGACY API ENDPOINTS (NOW AUTHENTICATED) ==========
                        // These endpoints now require authenticated roles
                        .requestMatchers("/api/analytics/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/grades**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/plant/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/groups/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/grade-prediction/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/admin-evaluation/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/teachergradingteamteach/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/assignment_gradingsystem/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/grades/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers("/api/progress/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/calendar/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Chat APIs - require authentication
                        .requestMatchers("/api/chat/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Email send API - teachers and admins only (sends via Gmail SMTP from the OCS account)
                        .requestMatchers("/api/email/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        .requestMatchers("/api/files/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // Sprint dates - GET requires authenticated roles
                        .requestMatchers(HttpMethod.GET, "/api/sprint-dates/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // User preferences - requires authentication (handled by default rule)
                        // ================================================================================

                        // ========== CHALLENGE SUBMISSION ==========
                        // Code runner challenge submissions - requires authentication
                        .requestMatchers(HttpMethod.POST, "/api/challenge-submission/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // ==========================================

                        // ========== ASSIGNMENT CREATOR SYNC ==========
                        // auto-create is how Pages frontmatter reaches Spring. The trusted Pages bot
                        // is provisioned with ROLE_ASSIGNMENT_SYNC and nothing else, so it is listed
                        // here to reach this one endpoint; the default /api/** rule below still keeps
                        // it out of everything else. ROLE_ASSIGNMENT_SYNC is never granted to students
                        // or teachers - only that bot account may set assignment creators.
                        .requestMatchers(HttpMethod.POST, "/api/assignments/auto-create")
                            .hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT", "ROLE_ASSIGNMENT_SYNC")
                        // =============================================

                        // ========== LOGIN LOCKS ==========
                        // Which accounts the wrong-password cap has locked, and ending a lock early:
                        // teachers and admins, for a student who is locked out in class.
                        .requestMatchers("/api/login-locks", "/api/login-locks/**").hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        // =================================

                        // ========== SIMILARITY SCAN ==========
                        // Reads every student's work and spends the teacher's own AI key, so teachers and
                        // admins only; student teachers and graders are refused here and in the service.
                        .requestMatchers("/api/assignments/*/similarity", "/api/assignments/*/similarity/**")
                            .hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        // =====================================

                        // ========== LESSON REQUIREMENTS ==========
                        // Teachers assign "complete N lessons of a unit" and read every assigned student's
                        // progress, so teachers and admins only (LessonRequirementApiRestController checks too).
                        .requestMatchers("/api/lesson-requirements", "/api/lesson-requirements/**")
                            .hasAnyAuthority("ROLE_TEACHER", "ROLE_ADMIN")
                        // =========================================

                        // ========== ASSIGNMENT SUBMISSION ==========
                        // Submission authors must be authenticated before their personal AI keys can be used.
                        .requestMatchers(HttpMethod.POST, "/api/submissions/**").authenticated()
                        // Assignment file uploads need a signed-in account; the handler also checks it is the student's own
                        .requestMatchers(HttpMethod.POST, "/api/assignment-submissions/upload").authenticated()
                        // ==========================================

                        // ========== CS PATHWAY SETUP REPORT ==========
                        // A student's Terminal has no JWT cookie, so the report upload is public and
                        // is tied to a student by the short-lived pairing code in its path. The
                        // pairing-code rule comes FIRST (first match wins) so only signed-in users get codes.
                        .requestMatchers(HttpMethod.POST, "/api/cs-pathway/setup-report/pairing-code").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        .requestMatchers(HttpMethod.POST, "/api/cs-pathway/setup-report/review/**").hasAnyAuthority("ROLE_ADMIN", "ROLE_TEACHER")
                        .requestMatchers(HttpMethod.POST, "/api/cs-pathway/setup-report/*").permitAll()
                        // =============================================

                        // ========== TOOLCHAIN TRAIL DEVICE PAIRING ==========
                        // The local agent has no JWT cookie. /pair is guarded by the one-time pairing
                        // code; /next and /results by the scoped agent token. Both are checked in
                        // ToolchainSessionService. Starting, polling and requesting checks (POST /sessions,
                        // GET /sessions/*, POST /sessions/*/check) stay under the default /api/** rule.
                        .requestMatchers(HttpMethod.POST, "/api/toolchain/pair").permitAll()
                        // /terminal is the public text of the agent's terminal.
                        .requestMatchers(HttpMethod.GET, "/api/toolchain/terminal").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/toolchain/sessions/*/next").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/toolchain/sessions/*/results").permitAll()
                        // ====================================================

                        // ========== OCS ANALYTICS ==========
                        // OCS Analytics endpoints - require authentication to associate data with user
                        .requestMatchers("/api/ocs-analytics/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // ===================================

                        // ========== UI BUILDER PUBLISHED PAGES ==========
                        // The gallery and a published page are readable without a login. Anonymous
                        // visitors get only pages a teacher approved for everyone, with no person's name
                        // (UiBuilderPublishedApiRestController). "*" is one path segment, so
                        // /published/{slug}/members/* and every other /api/ui-builder route stay below.
                        .requestMatchers(HttpMethod.GET, "/api/ui-builder/published", "/api/ui-builder/published/*").permitAll()
                        // ================================================

                        // ========== DEFAULT: ALL OTHER API ENDPOINTS ==========
                        // Secure by default - any endpoint not explicitly listed above requires authentication
                        .requestMatchers("/api/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN", "ROLE_TEACHER", "ROLE_STUDENT")
                        // ======================================================
                       
                )
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(jwtAuthenticationEntryPoint)
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json");
                            response.setCharacterEncoding("UTF-8");
                            response.getWriter().write("{\"error\":\"Forbidden\",\"message\":\"You do not have permission to access this resource.\"}");
                            response.getWriter().flush();
                        }))


                // Session related configuration
                .addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class)
                // Rate limit after the JWT filter so logged-in users are limited per user, not per IP
                .addFilterAfter(rateLimitFilter, JwtRequestFilter.class);

        return http.build();
    }

    @Bean(name = "apiEndpointRolePolicy")
    public Map<String, String> apiEndpointRolePolicy() {
        Map<String, String> policy = new LinkedHashMap<>();
        policy.put("/authenticate", "permitAll");
        policy.put("POST /authenticate", "permitAll");
        policy.put("/api/person/create", "permitAll");
        policy.put("/api/person/create/", "permitAll");
        policy.put("POST /api/person/create", "permitAll");
        policy.put("GET /api/person/capstones/mentors", "permitAll");
        policy.put("/api/person/capstones/**", "ROLE_MENTOR");
        policy.put("DELETE /api/person/**", "ROLE_ADMIN");
        policy.put("PUT /api/person/**", "ROLE_ADMIN");
        policy.put("GET /api/person/uid/**", "permitAll");
        // Face biometric endpoints
        policy.put("GET /api/face/faces", "ROLE_TEACHER|ROLE_ADMIN");
        policy.put("POST /api/face/register", "ROLE_USER|ROLE_STUDENT|ROLE_TEACHER|ROLE_ADMIN");
        policy.put("/api/face/**", "ROLE_TEACHER|ROLE_ADMIN");
        policy.put("POST /api/assignments/auto-create", "ROLE_USER|ROLE_ADMIN|ROLE_TEACHER|ROLE_STUDENT|ROLE_ASSIGNMENT_SYNC");
        policy.put("/api/assignments/*/similarity", "ROLE_TEACHER|ROLE_ADMIN");
        policy.put("/api/assignments/*/similarity/**", "ROLE_TEACHER|ROLE_ADMIN");
        policy.put("/api/gist-connection", "authenticated");
        policy.put("/api/lesson-files/**", "authenticated");
        policy.put("/api/ai-connections", "authenticated");
        policy.put("/api/ai-connections/**", "authenticated");
        policy.put("POST /api/submissions/**", "authenticated");
        policy.put("POST /api/grades/create-gist", "authenticated");
        policy.put("POST /api/cs-pathway/setup-report/pairing-code", "ROLE_USER|ROLE_ADMIN|ROLE_TEACHER|ROLE_STUDENT");
        policy.put("POST /api/cs-pathway/setup-report/review/**", "ROLE_ADMIN|ROLE_TEACHER");
        policy.put("POST /api/cs-pathway/setup-report/*", "permitAll");
        policy.put("POST /api/toolchain/pair", "permitAll");
        policy.put("GET /api/toolchain/terminal", "permitAll");
        policy.put("GET /api/toolchain/sessions/*/next", "permitAll");
        policy.put("POST /api/toolchain/sessions/*/results", "permitAll");
        policy.put("DELETE /api/pausemenu/**", "ROLE_ADMIN");
        policy.put("/api/pausemenu/**", "permitAll");
        policy.put("/api/leaderboard/**", "permitAll");
        policy.put("/api/exports/**", "ROLE_ADMIN");
        policy.put("/api/imports/**", "ROLE_ADMIN");
        policy.put("GET /api/ui-builder/published", "permitAll");
        policy.put("GET /api/ui-builder/published/*", "permitAll");
        policy.put("/api/**", "ROLE_USER|ROLE_ADMIN|ROLE_TEACHER|ROLE_STUDENT");
        return Map.copyOf(policy);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowCredentials(true);
        configuration.addAllowedOriginPattern("https://*.opencodingsociety.com");
        configuration.addAllowedOriginPattern("https://open-coding-society.github.io");
        configuration.addAllowedOriginPattern("http://127.0.0.1:4500");
        configuration.addAllowedOriginPattern("http://127.0.0.1:4599");
        configuration.addAllowedOriginPattern("http://127.0.0.1:4600");
        configuration.addAllowedOriginPattern("http://127.0.0.1:8585");
        configuration.addAllowedOriginPattern("http://127.0.0.1:4000");
        configuration.addAllowedOriginPattern("http://localhost:4000");
        configuration.addAllowedOriginPattern("http://localhost:4500");
        configuration.addAllowedOriginPattern("http://localhost:4599");
        configuration.addAllowedOriginPattern("http://localhost:4600");
        configuration.addAllowedOriginPattern("http://localhost:8585");
        configuration.addAllowedOriginPattern("https://opencodingsociety.com");
        configuration.addAllowedOriginPattern("http://opencodingsociety.com");
        configuration.addAllowedOriginPattern("https://pages.opencodingsociety.com");
        configuration.addAllowedOriginPattern("https://spring.opencodingsociety.com");
        configuration.addAllowedHeader("*");
        configuration.addAllowedMethod("*");
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

}
