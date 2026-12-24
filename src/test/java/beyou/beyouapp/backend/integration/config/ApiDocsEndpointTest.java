package beyou.beyouapp.backend.integration.config;

import beyou.beyouapp.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The frontend's contract types are generated from {@code /v3/api-docs}, so a springdoc or
 * Spring Boot bump that breaks the generator has to fail here, not at the next refresh.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class ApiDocsEndpointTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void generatesTheSpecWithRoutesAndSchemas() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/habit']").exists())
                .andExpect(jsonPath("$.components.schemas.UserResponseDTO.properties").isNotEmpty());
    }
}
