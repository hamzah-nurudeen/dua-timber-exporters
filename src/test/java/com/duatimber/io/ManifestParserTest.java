package com.duatimber.io;

import com.duatimber.domain.Consignment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ManifestParserTest {

    private static final Path SAMPLE_FILE = Path.of("data/VESSEL_002_manifest.log");

    @Test
    void parsesValidDomesticAndExportLines() throws ManifestException {
        Consignment domestic = ManifestParser.parseLine(SAMPLE_FILE, 1, "VESSEL_002,DUA002-01,DOMESTIC,28500");
        Consignment export = ManifestParser.parseLine(SAMPLE_FILE, 2, "VESSEL_002,DUA002-02,EXPORT,24363");

        assertEquals(new Consignment.Domestic("VESSEL_002", "DUA002-01", 28_500), domestic);
        assertEquals(new Consignment.Export("VESSEL_002", "DUA002-02", 24_363), export);
    }

    @Test
    void rejectsUnknownConsignmentTypeWithFileAndLineContext() {
        ManifestException ex = assertThrows(ManifestException.class,
                () -> ManifestParser.parseLine(SAMPLE_FILE, 17, "VESSEL_002,DUA002-17,TRANSHIPMENT,24000"));

        assertEquals(SAMPLE_FILE, ex.file());
        assertEquals(17, ex.lineNumber());
        assertTrue(ex.getMessage().contains("VESSEL_002_manifest.log"));
        assertTrue(ex.getMessage().contains("line 17"));
        assertTrue(ex.getMessage().contains("TRANSHIPMENT"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "VESSEL_002,DUA002-01,EXPORT",
            "VESSEL_002,DUA002-01,EXPORT,20000,EXTRA",
            "VESSEL_002,DUA002-01,EXPORT,20000,",
            ",DUA002-01,EXPORT,20000",
            "VESSEL_002, ,EXPORT,20000",
            "VESSEL_002,DUA002-01,export,20000",
            "VESSEL_002,DUA002-01,EXPORT,not_a_number",
            "VESSEL_002,DUA002-01,EXPORT,-500"
    })
    void rejectsMalformedLines(String badLine) {
        ManifestException ex = assertThrows(ManifestException.class,
                () -> ManifestParser.parseLine(SAMPLE_FILE, 5, badLine));

        assertEquals(5, ex.lineNumber());
    }
}
