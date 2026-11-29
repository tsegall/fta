/*
 * Copyright 2017-2026 Tim Segall
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.cobber.fta;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.testng.annotations.Test;

import com.cobber.fta.core.FTAException;
import com.cobber.fta.core.FTAPluginException;
import com.cobber.fta.core.FTAType;
import com.cobber.fta.core.Utils;
import com.cobber.fta.dates.DateTimeParser.DateResolutionMode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Regression tests for issues found in the 18.16.x whole-codebase review.
 */
public class TestReviewFixes {
	private static final Locale EN_US = Locale.forLanguageTag("en-US");
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static PluginDefinition inlineListPlugin(final String semanticType, final String[] members) {
		final PluginDefinition defn = new PluginDefinition();
		defn.semanticType = semanticType;
		defn.pluginType = "list";
		defn.content = new Content(members);
		defn.backout = ".*";
		defn.threshold = 95;
		defn.baseType = FTAType.STRING;
		defn.validLocales = PluginLocaleEntry.simple(new String[] { "*" });
		return defn;
	}

	/** Trace targeted at a different stream must be a no-op, not an NPE. */
	@Test(groups = { TestGroups.ALL })
	public void traceOtherStream() throws FTAException {
		final TextAnalyzer analysis = new TextAnalyzer("colA");
		analysis.setLocale(EN_US);
		analysis.setTrace("enabled=true,stream=otherCol");
		for (int i = 0; i < 30; i++)
			analysis.train("hello" + i);
		assertNotNull(analysis.getResult());
		assertNull(analysis.getTraceFilePath());
	}

	/** Trace explicitly disabled must be a no-op in bulk mode, serialize and merge. */
	@Test(groups = { TestGroups.ALL })
	public void traceDisabled() throws FTAException {
		final TextAnalyzer analysis = new TextAnalyzer("colA");
		analysis.setLocale(EN_US);
		analysis.setTrace("enabled=false");
		final Map<String, Long> bulk = new HashMap<>();
		bulk.put("x", 5L);
		bulk.put("y", 7L);
		analysis.trainBulk(bulk);
		assertNotNull(analysis.getResult());
		assertNotNull(analysis.serialize());
	}

	/** A serialized analyzer must not be able to define a plugin that reads from the local file system. */
	@Test(groups = { TestGroups.ALL, TestGroups.MERGE })
	public void deserializeRejectsFileContent() throws Exception {
		final TextAnalyzer analysis = new TextAnalyzer("colors");
		analysis.setLocale(EN_US);
		final List<PluginDefinition> plugins = new ArrayList<>();
		plugins.add(inlineListPlugin("TEST.COLORS", new String[] { "RED", "GREEN", "BLUE" }));
		analysis.getPlugins().registerPluginList(plugins, analysis.getConfig(), false);
		for (int i = 0; i < 30; i++)
			analysis.train(i % 2 == 0 ? "RED" : "BLUE");

		final ObjectNode root = (ObjectNode) MAPPER.readTree(analysis.serialize());
		final ObjectNode content = (ObjectNode) root.get("userDefinedPlugins").get(0).get("content");
		content.put("type", "file");
		content.put("reference", "/etc/passwd");
		content.remove("members");

		try {
			TextAnalyzer.deserialize(MAPPER.writeValueAsString(root));
			fail("Expected deserialize to reject 'file' content");
		}
		catch (FTAPluginException e) {
			assertTrue(e.getMessage().contains("'file' content"), e.getMessage());
		}
	}

	/** Trace options embedded in a serialized analyzer must be ignored. */
	@Test(groups = { TestGroups.ALL, TestGroups.MERGE })
	public void deserializeIgnoresTraceOptions() throws Exception {
		final TextAnalyzer analysis = new TextAnalyzer("colA");
		analysis.setLocale(EN_US);
		for (int i = 0; i < 30; i++)
			analysis.train("hello" + i);

		final ObjectNode root = (ObjectNode) MAPPER.readTree(analysis.serialize());
		((ObjectNode) root.get("analysisConfig")).put("traceOptions", "enabled=true,directory=" + System.getProperty("java.io.tmpdir"));

		final TextAnalyzer hydrated = TextAnalyzer.deserialize(MAPPER.writeValueAsString(root));
		// FTA_TRACE (a local setting) is still honored, so only check when it is not set in this environment
		if (System.getenv("FTA_TRACE") == null) {
			assertNull(hydrated.getConfig().getTraceOptions());
			assertNull(hydrated.getTraceFilePath());
		}
	}

	/** Two inline sets with colliding Arrays.hashCode ("AO" and "B0") must not share cached members. */
	@Test(groups = { TestGroups.ALL, TestGroups.PLUGINS })
	public void inlineContentCacheKey() {
		assertEquals(java.util.Arrays.hashCode(new String[] { "AO" }), java.util.Arrays.hashCode(new String[] { "B0" }));
		assertTrue(new SingletonSet(new Content(new String[] { "AO" })).getMembers().contains("AO"));
		assertTrue(new SingletonSet(new Content(new String[] { "B0" })).getMembers().contains("B0"));
	}

	/** Values containing backslashes must yield a regular expression that compiles and matches them. */
	@Test(groups = { TestGroups.ALL, TestGroups.STRINGS })
	public void backslashRegExp() throws FTAException {
		final String[] values = { "N\\A", "Y\\N", "N\\Y" };
		final TextAnalyzer analysis = new TextAnalyzer("flags");
		analysis.setLocale(EN_US);
		for (int i = 0; i < 60; i++)
			analysis.train(values[i % values.length]);
		final TextAnalysisResult result = analysis.getResult();
		final Pattern pattern = Pattern.compile(result.getRegExp());
		for (final String value : values)
			assertTrue(pattern.matcher(value).matches(), result.getRegExp() + " does not match " + value);
	}

	/** The plugin threshold must survive duplicate() and serialize/deserialize. */
	@Test(groups = { TestGroups.ALL, TestGroups.MERGE })
	public void pluginThresholdPropagates() throws FTAException {
		final TextAnalyzer analysis = new TextAnalyzer("colA");
		analysis.setLocale(EN_US);
		analysis.setPluginThreshold(100);
		assertEquals(analysis.duplicate().getPluginThreshold(), 100);
		for (int i = 0; i < 30; i++)
			analysis.train("hello" + i);
		assertEquals(TextAnalyzer.deserialize(analysis.serialize()).getPluginThreshold(), 100);
	}

	/** RecordAnalyzer columns must honor the template's plugin threshold (100 = strict). */
	@Test(groups = { TestGroups.ALL, TestGroups.PLUGINS })
	public void recordAnalyzerStrictThreshold() throws FTAException {
		final TextAnalyzer template = new TextAnalyzer(new AnalyzerContext(null, DateResolutionMode.Auto, "file", new String[] { "email" }));
		template.setLocale(EN_US);
		template.setPluginThreshold(100);
		final RecordAnalyzer analyzer = new RecordAnalyzer(template);
		assertEquals(analyzer.getAnalyzer(0).getPluginThreshold(), 100);

		for (int i = 0; i < 97; i++)
			analyzer.train(new String[] { "user" + i + "@example.com" });
		for (int i = 0; i < 3; i++)
			analyzer.train(new String[] { "not an email " + i });

		final TextAnalysisResult result = analyzer.getResult().getStreamResults()[0];
		assertNotEquals(result.getSemanticType(), "EMAIL");
	}

	/** Re-analysis must not leave the original analyzer marked as nested. */
	@Test(groups = { TestGroups.ALL })
	public void nestedDoesNotLeak() throws FTAException {
		final TextAnalyzer analysis = new TextAnalyzer("email");
		analysis.setLocale(EN_US);
		for (int i = 0; i < 40; i++)
			analysis.train("value" + (i % 8));
		assertFalse(analysis.getContext().isNested());
		analysis.getResult();
		assertFalse(analysis.getContext().isNested());
		assertFalse(analysis.duplicate().getContext() == analysis.getContext());
	}

	/** The AnalysisConfig copy constructor must copy every setting. */
	@Test(groups = { TestGroups.ALL })
	public void analysisConfigCopy() {
		final AnalysisConfig config = new AnalysisConfig(EN_US);
		config.setMaxInvalids(3);
		config.setHistogramBins(500);
		config.setPluginThreshold(97);
		config.configure(TextAnalyzer.Feature.ALLOW_ENGLISH_AMPM, false);

		final AnalysisConfig copy = new AnalysisConfig(config);
		assertEquals(copy.getMaxInvalids(), 3);
		assertEquals(copy.getHistogramBins(), 500);
		assertEquals(copy.getPluginThreshold(), 97);
		assertFalse(copy.isEnabled(TextAnalyzer.Feature.ALLOW_ENGLISH_AMPM));
		assertEquals(copy, config);
		assertEquals(copy.hashCode(), config.hashCode());

		// Feature flags participate in equality (merge relies on this to reject incompatible analyzers)
		copy.configure(TextAnalyzer.Feature.COLLECT_STATISTICS, false);
		assertNotEquals(copy, config);
	}

	/** Values starting with '<' are not HTML unless they look like HTML; JSON arrays are JSON. */
	@Test(groups = { TestGroups.ALL })
	public void streamFormatDetection() {
		final Map<String, Long> lessThan = new LinkedHashMap<>();
		lessThan.put("<5", 1L);
		lessThan.put("<10", 1L);
		lessThan.put("<20 years", 1L);
		assertEquals(Utils.determineStreamFormat(MAPPER, lessThan), "OTHER");

		final Map<String, Long> html = new LinkedHashMap<>();
		html.put("<b>bold</b>", 1L);
		html.put("<p>para", 1L);
		html.put("<br/>", 1L);
		assertEquals(Utils.determineStreamFormat(MAPPER, html), "HTML");

		final Map<String, Long> arrays = new LinkedHashMap<>();
		arrays.put("[1,2]", 1L);
		arrays.put("[3,4]", 1L);
		arrays.put("[\"a\"]", 1L);
		assertEquals(Utils.determineStreamFormat(MAPPER, arrays), "JSON");

		final Map<String, Long> notJson = new LinkedHashMap<>();
		notJson.put("{not json", 1L);
		notJson.put("{also not", 1L);
		assertEquals(Utils.determineStreamFormat(MAPPER, notJson), "OTHER");
	}

	/** Merged standard deviation must include the between-shard term when the shard means differ. */
	@Test(groups = { TestGroups.ALL, TestGroups.MERGE })
	public void mergeVariance() throws FTAException {
		final int perShard = 300;
		final TextAnalyzer shardA = new TextAnalyzer("value");
		final TextAnalyzer shardB = new TextAnalyzer("value");
		for (final TextAnalyzer shard : new TextAnalyzer[] { shardA, shardB }) {
			shard.setLocale(EN_US);
			// Plain numeric data - no Semantic Types needed (some built-ins require a larger maxCardinality)
			shard.configure(TextAnalyzer.Feature.DEFAULT_SEMANTIC_TYPES, false);
			shard.setMaxCardinality(100);
		}

		double sum = 0;
		double sumSq = 0;
		for (int i = 0; i < perShard; i++) {
			final double a = i / 100.0;
			final double b = 100 + i / 100.0;
			shardA.train(String.format(Locale.ROOT, "%.2f", a));
			shardB.train(String.format(Locale.ROOT, "%.2f", b));
			sum += a + b;
			sumSq += a * a + b * b;
		}
		final int n = 2 * perShard;
		final double expectedStdDev = Math.sqrt(sumSq / n - (sum / n) * (sum / n));

		final TextAnalysisResult merged = TextAnalyzer.merge(shardA, shardB).getResult();
		assertNotNull(merged.getStandardDeviation());
		assertEquals(merged.getStandardDeviation(), expectedStdDev, expectedStdDev * 0.01);
	}
}
