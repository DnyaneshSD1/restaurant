package com.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.IntegrationTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

/** Keeps the code and api/openapi.yaml telling the same story. */
class ContractTest extends IntegrationTest {
    private static final int CURRENT_PHASE = 6;
    @Autowired RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Test
    @SuppressWarnings("unchecked")
    void everyOperationOfThisPhaseExistsAndNothingIsUndocumented() throws IOException {
        Map<String, Object> spec = new Yaml().load(Files.readString(Path.of("../api/openapi.yaml")));
        Set<String> documented = new TreeSet<>();
        Set<String> due = new TreeSet<>();
        ((Map<String, Map<String, Map<String, Object>>>) spec.get("paths")).forEach((path, operations) -> operations.forEach((method, operation) -> {
            String name = method.toUpperCase() + " " + path.replaceAll("\\{\\w+}", "{}");
            documented.add(name);
            if ((int) operation.get("x-phase") <= CURRENT_PHASE) {
                due.add(name);
            }
        }));
        Set<String> built = new TreeSet<>();
        requestMappingHandlerMapping.getHandlerMethods().forEach((info, method) -> {
            if (method.getBeanType().getName().startsWith("com.platform") && !method.getBeanType().getSimpleName().startsWith("Probe")) {
                info.getPatternValues().forEach(p -> info.getMethodsCondition().getMethods()
                        .forEach(m -> built.add(m + " " + p.replace("/api/v1", "").replaceAll("\\{\\w+}", "{}"))));
            }
        });
        assertThat(documented).containsAll(built);
        assertThat(built).containsAll(due);
    }
}
