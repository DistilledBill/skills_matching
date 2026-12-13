package com.example.resumescreening.screening;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.example.resumescreening.assess.AnswerCache;
import com.example.resumescreening.assess.AssessmentException;
import com.example.resumescreening.assess.AssessmentRequest;
import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.assess.Question;
import com.example.resumescreening.job.JobSpec;

import org.springframework.stereotype.Service;

/**
 * Screens resumes against a job: one request per resume (all questions at once) to the active {@link Assessor},
 * requests in parallel, then policy and ranking in code.
 */
@Service
public class ScreeningService {

	private final Assessor assessor;

	private final AnswerCache cache;

	public ScreeningService(Assessor assessor, AnswerCache cache) {
		this.assessor = assessor;
		this.cache = cache;
	}

	public Assessor assessor() {
		return assessor;
	}

	public ScreeningReport screen(JobSpec job, List<ResumeDocument> resumes) {
		Map<String, Question> questions = QuestionBuilder.build(job);
		List<CandidateResult> results = new ArrayList<>();
		// Concurrency is capped by the assessor's HttpRetry; virtual threads just wait on it.
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<CandidateResult>> futures = resumes.stream()
				.map(resume -> executor.submit(() -> ScreeningPolicy.decide(resume.name(), job,
						assessor.evaluate(job.id(), request(job, resume, questions)))))
				.toList();
			for (Future<CandidateResult> future : futures) {
				results.add(join(future));
			}
		}
		results.sort(CandidateResult.RANKING);
		List<CandidateResult> ranked = new ArrayList<>();
		for (int i = 0; i < results.size(); i++) {
			ranked.add(results.get(i).withRank(i + 1));
		}
		return new ScreeningReport(job.id(), job.title(), ranked);
	}

	/** The request that would be made for this resume, before the active model turns it into its own wire format. */
	public AssessmentRequest request(JobSpec job, ResumeDocument resume) {
		return request(job, resume, QuestionBuilder.build(job));
	}

	/** The exact body that would be sent to the active model for this resume. */
	public Object wireRequest(JobSpec job, ResumeDocument resume) {
		return assessor.wireRequest(request(job, resume));
	}

	/** The cache key of this resume's request under the active model. */
	public String cacheKey(JobSpec job, ResumeDocument resume) {
		return cache.key(assessor.wireRequest(request(job, resume)));
	}

	/** Whether this exact request already has a cached answer for the job, so screening it makes no API call. */
	public boolean isCached(JobSpec job, AssessmentRequest request) {
		return cache.get(job.id(), cache.key(assessor.wireRequest(request))).isPresent();
	}

	/** How many answers are cached for this job, from any folder, upload, or earlier spec version. */
	public int cachedAnswers(JobSpec job) {
		return cache.count(job.id());
	}

	/** Deletes every cached answer for this job; the next screening asks the model again. Returns how many were removed. */
	public int clearCache(JobSpec job) {
		return cache.clear(job.id());
	}

	private AssessmentRequest request(JobSpec job, ResumeDocument resume, Map<String, Question> questions) {
		Map<String, Object> jobState = new LinkedHashMap<>();
		jobState.put("title", job.title());
		jobState.put("target_level", job.targetLevel().strip());
		jobState.put("summary", job.summary().strip());
		Map<String, Object> state = new LinkedHashMap<>();
		state.put("job", jobState);
		state.put("resume", Redactor.redact(resume.text()));
		return new AssessmentRequest(state, questions);
	}

	private static CandidateResult join(Future<CandidateResult> future) {
		try {
			return future.get();
		}
		catch (ExecutionException ex) {
			if (ex.getCause() instanceof RuntimeException runtime) {
				throw runtime;
			}
			throw new AssessmentException("Screening failed: " + ex.getCause(), null, ex.getCause());
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssessmentException("Interrupted while screening", null, ex);
		}
	}

}
