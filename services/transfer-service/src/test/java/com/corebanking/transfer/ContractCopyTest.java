package com.corebanking.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** In a full checkout, the schema copy in test resources must equal contracts/schemas. Skipped when built alone. */
class ContractCopyTest {

    @Test
    void schemaCopyMatchesSourceOfTruth() throws IOException {
        Path source = Path.of("../../contracts/schemas");
        Assumptions.assumeTrue(Files.isDirectory(source), "contracts folder not present; independent build");
        Path copy = Path.of("src/test/resources/contracts");
        for (String folder : new String[] {"transfer", "envelope"}) {
            try (Stream<Path> files = Files.list(source.resolve(folder))) {
                for (Path f : files.toList()) {
                    assertThat(copy.resolve(folder).resolve(f.getFileName())).as(f.toString()).hasSameTextualContentAs(f);
                }
            }
        }
    }
}
