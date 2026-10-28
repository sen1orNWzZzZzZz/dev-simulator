package com.example.devsim.studio.infrastructure;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.studio.domain.StudioDraft;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Compare-and-swap is performed by PostgreSQL, including concurrent first creation. */
@Repository
@Profile("!cli")
public class StudioDraftStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public StudioDraftStore(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc = jdbc; this.mapper = mapper; }

    public List<Snapshot> list(UUID tenant, UUID owner) {
        return jdbc.query("SELECT document::text, revision, updated_at FROM studio_draft WHERE tenant_id=? AND owner_id=? ORDER BY updated_at DESC LIMIT 100",
                (rs, row) -> snapshot(rs.getString(1), rs.getLong(2), rs.getTimestamp(3).toInstant()), tenant, owner);
    }
    public Snapshot get(UUID tenant, UUID owner, String id) {
        return jdbc.query("SELECT document::text, revision, updated_at FROM studio_draft WHERE tenant_id=? AND owner_id=? AND draft_id=?",
                (rs, row) -> snapshot(rs.getString(1), rs.getLong(2), rs.getTimestamp(3).toInstant()), tenant, owner, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("STUDIO_DRAFT_NOT_FOUND", "Draft not found"));
    }
    public Snapshot save(UUID tenant, UUID owner, StudioDraft draft, long baseRevision) {
        if (baseRevision < 0 || baseRevision == Long.MAX_VALUE) throw ApiException.badRequest("STUDIO_REVISION_INVALID", "Invalid baseRevision");
        String sql = baseRevision == 0
                ? "INSERT INTO studio_draft(tenant_id,owner_id,draft_id,document,revision) VALUES(?,?,?,?::jsonb,1) ON CONFLICT DO NOTHING RETURNING document::text,revision,updated_at"
                : "UPDATE studio_draft SET document=?::jsonb,revision=revision+1,updated_at=now() WHERE tenant_id=? AND owner_id=? AND draft_id=? AND revision=? RETURNING document::text,revision,updated_at";
        try {
            Object[] args = baseRevision == 0 ? new Object[]{tenant, owner, draft.id(), mapper.writeValueAsString(draft)}
                    : new Object[]{mapper.writeValueAsString(draft), tenant, owner, draft.id(), baseRevision};
            var rows = jdbc.query(sql, (rs, row) -> snapshot(rs.getString(1), rs.getLong(2), rs.getTimestamp(3).toInstant()), args);
            if (rows.isEmpty()) throw conflict(tenant, owner, draft.id());
            return rows.getFirst();
        } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    public void delete(UUID tenant, UUID owner, String id, long revision) {
        if (jdbc.update("DELETE FROM studio_draft WHERE tenant_id=? AND owner_id=? AND draft_id=? AND revision=?", tenant, owner, id, revision) == 0) throw conflict(tenant, owner, id);
    }
    private ApiException conflict(UUID tenant, UUID owner, String id) {
        Snapshot current = get(tenant, owner, id);
        return ApiException.conflict("STUDIO_REVISION_CONFLICT", "Draft changed; fetch the latest revision and merge before saving", Map.of("currentRevision", current.revision(), "updatedAt", current.updatedAt()));
    }
    private Snapshot snapshot(String json, long revision, Instant updatedAt) {
        try { return new Snapshot(mapper.readValue(json, StudioDraft.class), revision, updatedAt); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Invalid stored draft", e); }
    }
    public record Snapshot(StudioDraft draft, long revision, Instant updatedAt) {}
}
