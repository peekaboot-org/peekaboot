package org.peekaboot.testingapp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.peekaboot.testsupport.Checkout;

class PetClinicPlaywrightVersionTest {

    private static final Path ROOT = Checkout.ancestorHolding(PetClinicPlaywrightVersionTest.class, ".mvn");
    private static final Path PETCLINIC_POM = ROOT.resolve("peekaboot-petclinic/pom.xml");
    private static final Path TESTING_APP_POM = ROOT.resolve("peekaboot-testing-app/pom.xml");

    @Test
    void petClinicDrivesTheTestingAppsPlaywright() {
        var testingAppVersion = playwrightVersion(TESTING_APP_POM);
        assertThat(testingAppVersion)
                .as("playwright.version in peekaboot-testing-app/pom.xml")
                .isNotBlank();
        assertThat(playwrightVersion(PETCLINIC_POM))
                .as("set playwright.version in peekaboot-petclinic/pom.xml to the testing app's")
                .isEqualTo(testingAppVersion);
    }

    private static String playwrightVersion(Path pom) {
        try {
            var document =
                    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile());
            return XPathFactory.newInstance()
                    .newXPath()
                    .evaluate("/project/properties/playwright.version", document)
                    .strip();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read playwright.version from " + pom, e);
        }
    }
}
