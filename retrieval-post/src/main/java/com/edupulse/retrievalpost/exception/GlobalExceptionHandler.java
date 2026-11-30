package com.edupulse.retrievalpost.exception;

import com.edupulse.retrievalpost.answer.AnswerGenerationException;
import com.edupulse.retrievalpost.eval.EvaluationInProgressException;
import com.edupulse.retrievalpost.eval.GoldenSetException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps retrieval-post failures to RFC 9457 problem responses.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(InvalidQueryException.class)
    public ProblemDetail handleInvalidQuery(InvalidQueryException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "Request body is not valid JSON");
    }

    @ExceptionHandler(CandidateRetrievalException.class)
    public ProblemDetail handleRetrievalFailure(CandidateRetrievalException ex) {
        log.error("Candidate retrieval failed", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Candidate retrieval is temporarily unavailable");
    }

    @ExceptionHandler(AnswerGenerationException.class)
    public ProblemDetail handleGenerationFailure(AnswerGenerationException ex) {
        log.error("Answer generation failed", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Answer generation is temporarily unavailable");
    }

    @ExceptionHandler(EvaluationInProgressException.class)
    public ProblemDetail handleEvaluationInProgress(EvaluationInProgressException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(GoldenSetException.class)
    public ProblemDetail handleGoldenSetFailure(GoldenSetException ex) {
        log.error("Golden set could not be loaded", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Golden set could not be loaded");
    }
}
