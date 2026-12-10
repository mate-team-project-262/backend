package com.team262.moviematch.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.security.ParticipantTokenFilter;
import com.team262.moviematch.service.ParticipantTokenService;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
            UrlBasedCorsConfigurationSource corsConfigurationSource,
            ParticipantTokenService tokens, ObjectMapper mapper) throws Exception {
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        RequestMatcher rooms = paths.matcher("/rooms/**");
        // MVC redispatches the authenticated stream when it completes.
        RequestMatcher eventStream = paths.matcher(HttpMethod.GET, "/rooms/{code}/events");
        RequestMatcher eventStreamDispatch = request -> request.getDispatcherType() == DispatcherType.ASYNC
                && eventStream.matches(request);
        RequestMatcher create = paths.matcher(HttpMethod.POST, "/rooms");
        RequestMatcher join = paths.matcher(HttpMethod.POST, "/rooms/{code}/join");
        RequestMatcher protectedRooms = request -> rooms.matches(request)
                && !HttpMethod.OPTIONS.matches(request.getMethod())
                && !create.matches(request) && !join.matches(request);

        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.requireExplicitSave(true))
                .addFilterBefore(new ParticipantTokenFilter(protectedRooms, tokens, mapper), AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(eventStreamDispatch).permitAll()
                        .requestMatchers(protectedRooms).authenticated()
                        .requestMatchers(
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/prometheus"
                        ).permitAll()
                        .requestMatchers(
                                "/swagger-ui/**",
                                "/v3/api-docs/**",
                                "/swagger-ui.html"
                        ).permitAll()
                        .anyRequest()
                        .permitAll()
                ).build();
    }
}
