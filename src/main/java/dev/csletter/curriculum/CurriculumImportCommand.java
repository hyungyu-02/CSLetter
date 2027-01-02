package dev.csletter.curriculum;

import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "csletter.curriculum.import-file")
public class CurriculumImportCommand implements ApplicationRunner {
    private final CurriculumImporter importer;
    private final String path;
    private final ConfigurableApplicationContext context;

    public CurriculumImportCommand(
            CurriculumImporter importer,
            @Value("${csletter.curriculum.import-file}") String path,
            ConfigurableApplicationContext context) {
        this.importer = importer;
        this.path = path;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        try {
            int added = importer.importFile(Path.of(path));
            org.slf4j.LoggerFactory.getLogger(getClass()).info("Curriculum import completed: added={}", added);
        } finally {
            SpringApplication.exit(context);
        }
    }
}
