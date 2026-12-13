package org.peekaboot.petclinic;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * A pom's Boot parent and its dependencies outside test scope, with properties resolved.
 */
record PomDependencies(String parent, Map<String, String> properties, boolean managesDependencies,
		Map<String, DeclaredDependency> mainDependencies) {

	private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

	static PomDependencies read(Path pom) {
		if (!Files.exists(pom)) {
			throw new IllegalStateException(pom + " does not exist: run git submodule update --init");
		}
		Element project = parse(pom);
		Map<String, String> properties = new HashMap<>();
		Element propertiesElement = child(project, "properties");
		if (propertiesElement != null) {
			for (Element property : children(propertiesElement)) {
				properties.put(property.getTagName(), property.getTextContent().trim());
			}
		}
		Map<String, DeclaredDependency> dependencies = new LinkedHashMap<>();
		Element dependenciesElement = child(project, "dependencies");
		if (dependenciesElement != null) {
			for (Element dependency : children(dependenciesElement)) {
				DeclaredDependency declared = declaredDependency(dependency, properties);
				if (!declared.scope().equals("test")) {
					dependencies.put(declared.key(), declared);
				}
			}
		}
		Element parent = child(project, "parent");
		return new PomDependencies(
				text(parent, "groupId") + ":" + text(parent, "artifactId") + ":" + text(parent, "version"),
				properties, child(project, "dependencyManagement") != null, dependencies);
	}

	List<String> differencesFrom(PomDependencies upstream, Set<String> wrapperOnly, Set<String> ignoredProperties) {
		List<String> differences = new ArrayList<>();
		if (!parent.equals(upstream.parent)) {
			differences.add("parent: upstream " + upstream.parent + ", wrapper " + parent);
		}
		if (upstream.managesDependencies) {
			differences.add("dependencyManagement: upstream declares one, mirror it in the wrapper");
		}
		upstream.properties.forEach((name, expected) -> {
			String actual = properties.get(name);
			if (ignoredProperties.contains(name)) {
				return;
			}
			if (actual == null) {
				differences.add("property missing from the wrapper: " + name + " (" + expected + ")");
			}
			else if (!actual.equals(expected)) {
				differences.add("property differs: " + name + " upstream " + expected + ", wrapper " + actual);
			}
		});
		upstream.mainDependencies.forEach((key, expected) -> {
			DeclaredDependency actual = mainDependencies.get(key);
			if (actual == null) {
				differences.add("missing from the wrapper: " + key + " " + expected.describe());
			}
			else if (!actual.equals(expected)) {
				differences.add("differs: " + key + " upstream " + expected.describe() + ", wrapper "
						+ actual.describe());
			}
		});
		mainDependencies.forEach((key, actual) -> {
			if (!upstream.mainDependencies.containsKey(key) && !wrapperOnly.contains(key)) {
				differences.add("only in the wrapper: " + key + " " + actual.describe());
			}
		});
		return differences;
	}

	private static Element parse(Path pom) {
		try {
			try (InputStream input = Files.newInputStream(pom)) {
				return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input).getDocumentElement();
			}
		}
		catch (IOException | SAXException | ParserConfigurationException ex) {
			throw new IllegalStateException("Cannot read " + pom, ex);
		}
	}

	private static DeclaredDependency declaredDependency(Element dependency, Map<String, String> properties) {
		String version = text(dependency, "version");
		String scope = text(dependency, "scope");
		return new DeclaredDependency(key(dependency),
				version.isEmpty() ? "managed" : resolve(version, properties),
				scope.isEmpty() ? "compile" : scope, text(dependency, "optional").equals("true"));
	}

	private static String key(Element dependency) {
		String key = text(dependency, "groupId") + ":" + text(dependency, "artifactId");
		String type = text(dependency, "type");
		String classifier = text(dependency, "classifier");
		if (type.isEmpty() && classifier.isEmpty()) {
			return key;
		}
		return key + ":" + (type.isEmpty() ? "jar" : type) + (classifier.isEmpty() ? "" : ":" + classifier);
	}

	private static String resolve(String value, Map<String, String> properties) {
		Matcher placeholder = PLACEHOLDER.matcher(value);
		StringBuilder resolved = new StringBuilder();
		while (placeholder.find()) {
			String replacement = properties.get(placeholder.group(1));
			if (replacement == null) {
				throw new IllegalStateException("Unresolvable placeholder " + placeholder.group());
			}
			placeholder.appendReplacement(resolved, Matcher.quoteReplacement(replacement));
		}
		return placeholder.appendTail(resolved).toString();
	}

	private static Element child(Element parent, String name) {
		return children(parent).stream().filter((element) -> element.getTagName().equals(name)).findFirst().orElse(null);
	}

	private static String text(Element parent, String name) {
		Element child = child(parent, name);
		return (child != null) ? child.getTextContent().trim() : "";
	}

	private static List<Element> children(Element parent) {
		List<Element> elements = new ArrayList<>();
		for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node instanceof Element element) {
				elements.add(element);
			}
		}
		return elements;
	}

}
