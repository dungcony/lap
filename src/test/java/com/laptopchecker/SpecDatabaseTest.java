package com.laptopchecker;

import com.laptopchecker.db.SpecDatabase;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpecDatabaseTest {

    @Test
    void loadsAllEmbeddedDatabasesAndMatchesEntries() {
        SpecDatabase db = SpecDatabase.getInstance();
        assertFalse(db.gpus().isEmpty());

        var rtx3060 = db.findGpuByPciId("10DE", "2503");
        assertTrue(rtx3060.isPresent());
        assertTrue(rtx3060.get().canonicalName().contains("3060"));

        var gtx960 = db.findGpuByPciId("10de", "1401");
        assertTrue(gtx960.isPresent());
        assertTrue(gtx960.get().commonFakeDonor());

        var byName = db.findGpuByReportedName("NVIDIA GeForce GTX 1050 Ti", false);
        assertTrue(byName.isPresent());
        assertEquals("nvidia_gtx1050ti", byName.get().id());

        var ssd = db.findSsdModel("Samsung SSD 980 PRO 1TB");
        assertTrue(ssd.isPresent());
        assertEquals(7000.0, ssd.get().ratedReadMb());

        var laptop = db.findLaptopSpec("LENOVO", "20W00050VN ThinkPad T14 Gen 2", "LENOVO_MT_20W0");
        assertTrue(laptop.isPresent());
        assertTrue(laptop.get().modelName().contains("T14"));
    }
}
