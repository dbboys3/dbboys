package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;

public class SqlResultPanelsStructureTest {

    @Test
    public void sqlTabFxmlIdsMatchControllerFieldsAndSummaryHasOwnContainer() throws Exception {
        Document doc = parseXml("resources/fxml/SqlTab.fxml");
        assertAllFxIdsExist(doc, SqlTabController.class);

        Element summaryTab = findByFxId(doc.getDocumentElement(), "resultsetSummaryTab");
        Assert.assertNotNull(summaryTab, "summary tab exists");
        List<Element> elements = directElementChildren(summaryTab);
        Assert.assertEquals(1, elements.size(), "summary tab has a single root content container");
        Element borderPane = elements.get(0);
        Assert.assertEquals("BorderPane", borderPane.getTagName(), "summary uses BorderPane");
        Element bottomBar = findByFxId(borderPane, "resultSummaryToolbar");
        Assert.assertNotNull(bottomBar, "summary bottom toolbar exists");
        Assert.assertEquals("HBox", bottomBar.getTagName(), "summary toolbar is HBox");

        Assert.assertNull(findByFxIdOrNull(summaryTab, "explain_result_stackpane"),
                "explain pane is not stacked inside summary tab");
    }

    @Test
    public void resultSetFxmlIdsMatchFieldsAndTableUsesVBoxGrowth() throws Exception {
        Document doc = parseXml("resources/fxml/ResultSetTab.fxml");
        assertAllFxIdsExist(doc, ResultSetTabController.class);

        Element root = doc.getDocumentElement();
        Assert.assertEquals("VBox", root.getTagName(), "result view root is VBox");
        List<Element> children = directElementChildren(root);
        Assert.assertEquals(3, children.size(), "top bar, growing table box, bottom toolbar");
        Assert.assertEquals("lastSqlBar", children.get(0).getAttribute("fx:id"), "top bar first");
        Assert.assertEquals("resultSetTableBox", children.get(1).getAttribute("fx:id"), "table box middle");
        Assert.assertEquals("ALWAYS", children.get(1).getAttribute("VBox.vgrow"), "table box grows");
        Assert.assertEquals("resultSetButtonHBox", children.get(2).getAttribute("fx:id"), "bottom toolbar last");
        Assert.assertEquals("NEVER", children.get(2).getAttribute("VBox.vgrow"), "bottom toolbar keeps pref height");
    }

    @Test
    public void explainTabLabelKeyExistsInAllBundles() {
        for (Locale locale : List.of(Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE, Locale.ENGLISH)) {
            ResourceBundle bundle = ResourceBundle.getBundle("i18n.messages", locale);
            String value = bundle.getString("sql.tab.explain");
            Assert.assertTrue(value != null && !value.isBlank() && !value.equals("sql.tab.explain"),
                    "sql.tab.explain present for " + locale);
        }
    }

    private static Document parseXml(String path) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        Document doc = factory.newDocumentBuilder().parse(new File(path));
        doc.getDocumentElement().normalize();
        return doc;
    }

    private static void assertAllFxIdsExist(Document doc, Class<?> controllerClass) {
        for (Field field : controllerClass.getDeclaredFields()) {
            if (field.getAnnotation(javafx.fxml.FXML.class) == null) {
                continue;
            }
            Assert.assertNotNull(findByFxIdOrNull(doc.getDocumentElement(), field.getName()),
                    controllerClass.getSimpleName() + " @FXML field " + field.getName() + " has fx:id in FXML");
        }
    }

    private static Element findByFxId(Element root, String fxId) {
        Element found = findByFxIdOrNull(root, fxId);
        Assert.assertNotNull(found, "fx:id=" + fxId + " exists in FXML");
        return found;
    }

    private static Element findByFxIdOrNull(Element root, String fxId) {
        if (fxId.equals(root.getAttribute("fx:id"))) {
            return root;
        }
        NodeList all = root.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            if (fxId.equals(el.getAttribute("fx:id"))) {
                return el;
            }
        }
        return null;
    }

    private static List<Element> directElementChildren(Element parent) {
        List<Element> result = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element element) {
                result.add(element);
            }
        }
        return result;
    }
}
