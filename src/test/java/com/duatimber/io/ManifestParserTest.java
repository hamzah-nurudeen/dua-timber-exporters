package com.duatimber.io;

import com.duatimber.domain.Consignment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ManifestParserTest {

    private static final Path SAMPLE_FILE = Path.of("VESSEL_002_manifest.log");

    @Test
    void parsesValidDomesticAndExportLines() throws ManifestException {
        Consignment domestic = ManifestParser.parseLine(SAMPLE_FILE, 1, "VESSEL_002,DUA002-01,DOMESTIC,28500");
        Consignment export = ManifestParser.parseLine(SAMPLE_FILE, 2, "VESSEL_002,DUA002-02,EXPORT,24363");

        assertEquals(new Consignment.Domestic("VESSEL_002", "DUA002-01", 28_500), domestic);
        assertEquals(new Consignment.Export("VESSEL_002", "DUA002-02", 24_363), export);
    }

    @Test
    void stripsTrailingCarriageReturnFromCrlfLines() throws ManifestException {
        Consignment export = ManifestParser.parseLine(SAMPLE_FILE, 3, "VESSEL_002,DUA002-03,EXPORT,24363\r");

        assertEquals(new Consignment.Export("VESSEL_002", "DUA002-03", 24_363), export);
    }

    @Test
    void rejectsUnknownConsignmentTypeWithFileAndLineContext() {
        ManifestException ex = assertThrows(ManifestException.class,
                () -> ManifestParser.parseLine(SAMPLE_FILE, 17, "VESSEL_002,DUA002-17,TRANSHIPMENT,24000"));

        assertEquals(SAMPLE_FILE, ex.file());
        assertEquals(17, ex.lineNumber());
        assertTrue(ex.getMessage().contains("VESSEL_002_manifest.log"));
        assertTrue(ex.getMessage().contains("line 17"));
        assertTrue(ex.getMessage().contains("unknown consignment type 'TRANSHIPMENT'"));
    }

    @ParameterizedTest
    @MethodSource("malformedLines")
    void rejectsMalformedLinesWithSpecificReason(String badLine, String expectedReason) {
        ManifestException ex = assertThrows(ManifestException.class,
                () -> ManifestParser.parseLine(SAMPLE_FILE, 5, badLine));

        assertEquals(5, ex.lineNumber());
        assertTrue(ex.getMessage().contains(expectedReason),
                "Expected message containing '" + expectedReason + "' but got: " + ex.getMessage());
    }

    private static Stream<Arguments> malformedLines() {
        return Stream.of(
                Arguments.of("", "expected 4 comma-separated fields but found 1"),
                Arguments.of("VESSEL_002,DUA002-01,EXPORT", "expected 4 comma-separated fields but found 3"),
                Arguments.of("VESSEL_002,DUA002-01,EXPORT,20000,EXTRA",
                        "expected 4 comma-separated fields but found 5"),
                Arguments.of("VESSEL_002,DUA002-01,EXPORT,20000,",
                        "expected 4 comma-separated fields but found 5"),
                Arguments.of(",DUA002-01,EXPORT,20000", "blank vessel name"),
                Arguments.of("VESSEL_002, ,EXPORT,20000", "blank container ID"),
                Arguments.of("VESSEL_002,DUA002-01,export,20000", "unknown consignment type 'export'"),
                Arguments.of("VESSEL_002,DUA002-01,EXPORT,not_a_number", "invalid weight 'not_a_number'"),
                Arguments.of("VESSEL_002,DUA002-01,EXPORT,-500", "negative weight -500")
        );
    }
}
