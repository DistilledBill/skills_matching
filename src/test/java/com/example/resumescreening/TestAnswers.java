package com.example.resumescreening;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.example.resumescreening.assess.Answer;
import com.example.resumescreening.assess.Assessment;
import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.config.ScreeningProperties;
import com.example.resumescreening.job.JobSpec;
import com.example.resumescreening.job.JobSpecRepository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/** Builds hand-written System One responses for the sample job. */
public final class TestAnswers {

	public static final String JOB_ID = "senior_backend_engineer";

	/** Folder under {@code resumes/} holding the sample resumes for {@link #JOB_ID}. */
	public static final String RESUMES_FOLDER = JOB_ID + "_candidates";

	private final JobSpec job;

	private final Map<String, Double> nouls = new HashMap<>();

	private final Map<String, double[]> scores = new HashMap<>();

	private final java.util.Set<String> refused = new java.util.HashSet<>();

	private TestAnswers(JobSpec job) {
		this.job = job;
	}

	/**
	 * Makes a mocked {@link Assessor} behave like the TypeSafe one for everything except the HTTP call: it names
	 * its provider and model, and its wire request is the request itself, so cache keys differ per resume.
	 */
	public static void stub(Assessor assessor) {
		given(assessor.provider()).willReturn(ScreeningProperties.Provider.TYPESAFE);
		given(assessor.model()).willReturn("jev-latest");
		given(assessor.enabled()).willReturn(true);
		given(assessor.wireRequest(any())).willAnswer(call -> call.getArgument(0));
	}

	public static JobSpec sampleJob() {
		return new JobSpecRepository(new ScreeningProperties(Path.of("jobs"), Path.of("resumes"), ScreeningProperties.Provider.TYPESAFE)).get(JOB_ID);
	}

	/** Every must-have at 0.95; every skill at its top level with confidence 0.9. */
	public static TestAnswers strong(JobSpec job) {
		TestAnswers answers = new TestAnswers(job);
		job.mustHaves().forEach(m -> answers.mustHave(m.id(), 0.95));
		job.skills().forEach(c -> answers.score(c.id(), c.maxLevel(), 0.9));
		return answers;
	}

	public TestAnswers mustHave(String id, double noul) {
		nouls.put(id, noul);
		return this;
	}

	/** The model declines this must-have or skill (by id, without the must_/skill_ prefix). */
	public TestAnswers refuse(String id) {
		refused.add(id);
		return this;
	}

	public TestAnswers score(String id, double score, double confidence) {
		scores.put(id, new double[] { score, confidence });
		return this;
	}

	public Assessment response() {
		Map<String, Answer> answers = new LinkedHashMap<>();
		job.mustHaves()
			.forEach(m -> answers.put("must_" + m.id(),
					refused.contains(m.id()) ? new Answer.Refusal() : new Answer.Noul(nouls.get(m.id()))));
		for (JobSpec.Skill c : job.skills()) {
			if (refused.contains(c.id())) {
				answers.put("skill_" + c.id(), new Answer.Refusal());
				continue;
			}
			double[] s = scores.get(c.id());
			Map<String, String> legend = new LinkedHashMap<>();
			Map<String, Double> probabilities = new LinkedHashMap<>();
			for (int i = 0; i < c.levels().size(); i++) {
				legend.put(String.valueOf(i), c.levels().get(i));
				probabilities.put(String.valueOf(i), i == Math.round(s[0]) ? 1.0 : 0.0);
			}
			answers.put("skill_" + c.id(), new Answer.Score(s[0], s[1], legend, probabilities));
		}
		return new Assessment("jev-test", answers, new Assessment.Usage(1, 1));
	}

}
