package my.project.productservice;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Docker images of the infrastructure services, read from the root {@code docker-compose.yml}.
 * Tests and the local environment run the same versions, and a Dependabot pull request that bumps
 * an image in compose is checked by the integration tests against that new image.
 */
public final class ComposeImages {

    private ComposeImages() {
    }

    /** The {@code image} of a compose service, e.g. {@code image("postgres")} returns {@code "postgres:19"}. */
    @SuppressWarnings("unchecked")
    public static String image(String service) {
        Path composeFile = findComposeFile();
        try (Reader reader = Files.newBufferedReader(composeFile)) {
            Map<String, Object> compose = new Yaml().load(reader);
            Map<String, Object> services = (Map<String, Object>) compose.get("services");
            Map<String, Object> definition = (Map<String, Object>) services.get(service);
            if (definition == null || !(definition.get("image") instanceof String image)) {
                throw new IllegalStateException("No image for service '%s' in %s".formatted(service, composeFile));
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Tests run in the module directory: the compose file is in the project root, one level up. */
    private static Path findComposeFile() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docker-compose.yml");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("docker-compose.yml not found above " + Path.of("").toAbsolutePath());
    }
}
