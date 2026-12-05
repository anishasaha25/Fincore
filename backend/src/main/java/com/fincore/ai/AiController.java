package com.fincore.ai;

import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff-facing AI endpoints. Security config already limits {@code /api/admin/**}: reads for
 * admins and auditors, writes (generating a review) for admins only.
 */
@Tag(name = "AI")
@RestController
public class AiController {
    public record AiStatus(boolean enabled, String provider, String chatModel, String fastModel) {}

    private final FraudReviewService reviews;
    private final LlmClient llm;
    private final AiProperties props;

    public AiController(FraudReviewService reviews, LlmClient llm, AiProperties props) {
        this.reviews = reviews;
        this.llm = llm;
        this.props = props;
    }

    @GetMapping("/api/ai/status")
    public AiStatus status() {
        return new AiStatus(llm.enabled(), llm.provider(), props.chatModel(), props.fastModel());
    }

    /** The stored review, or 204 when nobody has asked for one yet (not an error). */
    @GetMapping("/api/admin/fraud/flags/{id}/ai-review")
    public ResponseEntity<FraudReviewService.Review> review(@PathVariable long id) {
        return reviews.find(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/api/admin/fraud/flags/{id}/ai-review")
    public FraudReviewService.Review generate(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return reviews.generate(Principals.actor(jwt), id);
    }
}
