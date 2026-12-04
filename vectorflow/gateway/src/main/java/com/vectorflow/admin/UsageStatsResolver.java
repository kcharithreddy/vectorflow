package com.vectorflow.admin;

import com.vectorflow.model.Role;
import com.vectorflow.security.GraphQlAuthGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

/** Admin-only usage dashboard data. */
@Controller
@RequiredArgsConstructor
public class UsageStatsResolver {

    private final GraphQlAuthGuard authGuard;
    private final UsageStatsService usageStatsService;

    @QueryMapping
    public UsageStatsService.UsageStats usageStats(@Argument Integer days) {
        authGuard.requireRole(Role.ADMIN);
        return usageStatsService.stats(days == null ? 14 : days);
    }
}
