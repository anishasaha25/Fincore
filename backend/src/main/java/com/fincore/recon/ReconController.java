package com.fincore.recon;

import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Admin · Reconciliation")
@RestController
@RequestMapping("/api/admin/recon")
public class ReconController {
    private final ReconService recon;

    public ReconController(ReconService recon) { this.recon = recon; }

    @PostMapping(path = "/runs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ReconService.RunView> run(@AuthenticationPrincipal Jwt jwt, @RequestParam long accountId,
                                                    @RequestPart("file") MultipartFile file) throws IOException {
        String name = file.getOriginalFilename() == null ? "statement.csv" : file.getOriginalFilename().replaceAll("[^A-Za-z0-9._-]", "_");
        return ResponseEntity.status(201).body(recon.run(Principals.actor(jwt), accountId, name, file.getBytes()));
    }

    @GetMapping("/runs")
    public List<ReconService.RunView> runs() { return recon.list(); }

    @GetMapping("/runs/{id}")
    public ReconService.RunView run(@PathVariable long id) { return recon.get(id); }

    @GetMapping("/runs/{id}/lines")
    public List<ReconService.LineView> lines(@PathVariable long id, @RequestParam(required = false) String outcome) {
        return recon.lines(id, outcome);
    }

    @GetMapping("/runs/{id}/missing")
    public List<ReconService.MissingView> missing(@PathVariable long id) { return recon.missing(id); }

    @GetMapping(path = "/runs/{id}/report.csv", produces = "text/csv")
    public ResponseEntity<String> report(@PathVariable long id) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("recon-run-" + id + ".csv").build().toString())
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(recon.reportCsv(id));
    }

    @GetMapping(path = "/sample-statement.csv", produces = "text/csv")
    public ResponseEntity<String> sample(@RequestParam long accountId, @RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("statement-" + accountId + ".csv").build().toString())
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(recon.sampleStatement(accountId, Math.min(Math.max(days, 1), 365)));
    }
}
