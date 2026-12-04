package com.vectorflow.admin;

import com.vectorflow.config.GraphQlSecurityConfig;
import com.vectorflow.graphql.GraphQlTypes.AuthResponse;
import com.vectorflow.graphql.GraphQlTypes.DeleteResponse;
import com.vectorflow.graphql.GraphQlTypes.UserOutput;
import com.vectorflow.model.Role;
import com.vectorflow.model.User;
import com.vectorflow.security.GraphQlAuthGuard;
import com.vectorflow.service.AuthService;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.ContextValue;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

import java.util.List;

/** Users page (admins) and Account settings (everyone). */
@Controller
@RequiredArgsConstructor
public class UserAdminResolver {

    private final GraphQlAuthGuard authGuard;
    private final UserAdminService userAdminService;
    private final AuthService authService;

    public record CreateUserInput(String email, String role, String password) {}

    @QueryMapping
    public List<UserAdminService.UserAccount> users() {
        authGuard.requireRole(Role.ADMIN);
        return userAdminService.list();
    }

    @MutationMapping
    public UserAdminService.AccountWithPassword createUser(@Argument CreateUserInput input) {
        User admin = authGuard.requireRole(Role.ADMIN);
        return userAdminService.create(admin, input.email(), input.role(), input.password());
    }

    @MutationMapping
    public UserAdminService.AccountWithPassword resetUserPassword(@Argument String userId) {
        User admin = authGuard.requireRole(Role.ADMIN);
        return userAdminService.resetPassword(admin, userId);
    }

    @MutationMapping
    public DeleteResponse deleteUser(@Argument String userId) {
        User admin = authGuard.requireRole(Role.ADMIN);
        userAdminService.delete(admin, userId);
        return new DeleteResponse(true, "User deleted");
    }

    @MutationMapping
    public AuthResponse changePassword(@Argument String currentPassword, @Argument String newPassword,
                                       @ContextValue(name = GraphQlSecurityConfig.CLIENT_IP, required = false) String clientIp) {
        User user = authGuard.requireAuth();
        var result = authService.changePassword(user, currentPassword, newPassword, clientIp);
        return new AuthResponse(result.token(), UserOutput.from(result.user()));
    }
}
