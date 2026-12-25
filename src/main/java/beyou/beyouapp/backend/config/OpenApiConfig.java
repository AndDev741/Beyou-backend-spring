package beyou.beyouapp.backend.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What the generated OpenAPI spec says about the API as a whole. Routes and schemas come from the code. */
@Configuration
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true")
public class OpenApiConfig {

    @Bean
    OpenAPI beyouApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Beyou API")
                        .version("v1")
                        .description("Habits, goals, routines, tasks, notebook and the assistant. "
                                + "The access token comes back in the X-Access-Token response header of the sign-in "
                                + "and refresh routes, and is sent as a bearer token on every other call."))
                .components(new Components().addSecuritySchemes("accessToken", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT"))
                        .addSecuritySchemes("agentToken", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .description("From /oauth/token. Opens /mcp and nothing else.")))
                .addSecurityItem(new SecurityRequirement().addList("accessToken"));
    }
}
