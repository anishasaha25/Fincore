package com.fincore.ai;

import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Assistant")
@Validated
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    public record ChatTurn(@NotNull @Pattern(regexp = "user|assistant") String role, @NotBlank @Size(max = 2000) String content) {}
    public record AskRequest(@NotNull @Size(min = 1, max = 30) List<@Valid ChatTurn> messages) {}

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) { this.assistant = assistant; }

    @GetMapping("/status")
    public AssistantService.Status status(@AuthenticationPrincipal Jwt jwt) {
        return assistant.status(Principals.actor(jwt));
    }

    @PostMapping("/ask")
    public AssistantService.Reply ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AskRequest r) {
        return assistant.ask(Principals.actor(jwt), r.messages().stream().map(m -> new AssistantService.Turn(m.role(), m.content())).toList());
    }
}
