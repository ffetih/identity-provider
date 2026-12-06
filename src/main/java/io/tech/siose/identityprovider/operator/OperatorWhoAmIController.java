package io.tech.siose.identityprovider.operator;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Operator")
@RestController
@RequestMapping("/v1/operator")
class OperatorWhoAmIController {

    private static final String ROLE_PREFIX = "ROLE_";

    @GetMapping("/whoami")
    @Operation(operationId = "whoAmI")
    WhoAmIResponse whoAmI(@AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        List<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith(ROLE_PREFIX))
                .map(authority -> authority.substring(ROLE_PREFIX.length()))
                .sorted()
                .toList();
        return new WhoAmIResponse(jwt.getSubject(), roles);
    }

    record WhoAmIResponse(String subject, List<String> roles) {}
}
