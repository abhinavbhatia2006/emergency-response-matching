package org.sahara;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.*;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.*;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.*;

@Configuration
class ApiContract {
    @Bean
    OpenAPI contract() {
        return new OpenAPI().info(new Info().title("Sahara").version("1.0.0"))
            .components(new Components().addSecuritySchemes("session",new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.COOKIE).name(Security.COOKIE)))
            .addSecurityItem(new SecurityRequirement().addList("session"));
    }

    @Bean
    OpenApiCustomizer clientHeaders() {
        return spec->spec.getPaths().forEach((path,item)->item.readOperationsMap().forEach((method,op)->{
            op.addParametersItem(new HeaderParameter().name("Sahara-API-Version").schema(new StringSchema()._default("1")));
            if (method!=PathItem.HttpMethod.GET)
                op.addParametersItem(new HeaderParameter().name("X-Sahara").required(true).schema(new StringSchema()._default("1")));
            if (path.equals("/api/mail") || method==PathItem.HttpMethod.POST &&
                    Set.of("/api/session","/api/register","/api/recover","/api/forgot").contains(path))
                op.setSecurity(List.of());
        }));
    }
}
