package org.bwongo.openmrs.sync.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ConnectorRegistryServiceTest {
    @Test
    void typeConstrainedAuthenticationQueriesOnlyTheExpectedConnectorType() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("connector_type=?"), eq("openmrs-fhir"), eq("REST_FHIR")))
                .thenReturn(List.of());
        ConnectorRegistryService registry = new ConnectorRegistryService(db);

        assertThat(registry.authenticate("openmrs-fhir", "valid-token", "REST_FHIR")).isFalse();

        verify(db).queryForList(contains("connector_type=?"), eq("openmrs-fhir"), eq("REST_FHIR"));
    }

    @Test
    void genericAuthenticationDoesNotApplyAFhirTypeConstraint() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("connector_id=? AND enabled=TRUE"), eq("generic-connector")))
                .thenReturn(List.of());
        ConnectorRegistryService registry = new ConnectorRegistryService(db);

        assertThat(registry.authenticate("generic-connector", "valid-token")).isFalse();

        verify(db).queryForList(contains("connector_id=? AND enabled=TRUE"), eq("generic-connector"));
    }
}
