package io.github.psknlr.nsclcagent;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FileRulesTest {
    @Test
    public void keepsOrdinaryExportNames() {
        assertEquals("nsclc-case-IIIB_EGFR_EGFR_L858R.json",
                FileRules.safeName("nsclc-case-IIIB_EGFR_EGFR_L858R.json"));
        assertEquals("nsclc-case-新会诊.json", FileRules.safeName("nsclc-case-新会诊.json"));
    }

    @Test
    public void neutralisesPathsAndOddCharacters() {
        assertEquals("a_b_c.json", FileRules.safeName("a/b\\c.json"));
        assertEquals("x_y_.json", FileRules.safeName("x:y?.json"));
        assertEquals("hidden.json", FileRules.safeName("..hidden.json"));
        assertEquals("tab_.json", FileRules.safeName("tab\t.json"));
    }

    @Test
    public void fallsBackWhenNothingIsLeft() {
        assertEquals(FileRules.FALLBACK_NAME, FileRules.safeName(null));
        assertEquals(FileRules.FALLBACK_NAME, FileRules.safeName("   "));
        assertEquals(FileRules.FALLBACK_NAME, FileRules.safeName("..."));
    }

    @Test
    public void longNamesKeepTheirExtension() {
        String name = FileRules.safeName("x".repeat(300) + ".json");
        assertEquals(120, name.length());
        assertTrue(name.endsWith(".json"));
    }

    @Test
    public void imagesKeepTheirTypes() {
        assertArrayEquals(new String[] {"image/*"}, FileRules.pickerTypes(new String[] {"image/*"}));
        assertArrayEquals(new String[] {"image/png", "image/jpeg"},
                FileRules.pickerTypes(new String[] {"image/png, image/jpeg"}));
        assertArrayEquals(new String[] {"image/png"},
                FileRules.pickerTypes(new String[] {"IMAGE/PNG", "image/png"}));
    }

    @Test
    public void anythingElseListsAllFiles() {
        String[] all = {"*/*"};
        assertArrayEquals(all, FileRules.pickerTypes(new String[] {"application/json"}));
        assertArrayEquals(all, FileRules.pickerTypes(new String[] {"image/*", ".json"}));
        assertArrayEquals(all, FileRules.pickerTypes(new String[] {""}));
        assertArrayEquals(all, FileRules.pickerTypes(new String[0]));
        assertArrayEquals(all, FileRules.pickerTypes(null));
    }
}
