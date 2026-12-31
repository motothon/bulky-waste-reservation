package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.NoSuchElementException;
import jp.kakuu.bulkywaste.application.PaymentGateway;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 入力が原因の失敗は 4xx にする（500 にしない）。決まりに合わない操作は 422、今の状態とぶつかる操作は 409、 見つからない URL は 404、形の崩れた入力は
 * 400。決済会社に届かないときだけ 503。
 *
 * <p>/api/ は JSON（ProblemDetail）、それ以外は画面で返す。
 */
@ControllerAdvice
public class ErrorMapping {

  private static final Logger log = LoggerFactory.getLogger(ErrorMapping.class);

  @ExceptionHandler(RuleViolation.class)
  public Object rule(RuleViolation e, HttpServletRequest req, HttpServletResponse res) {
    var status = e.kind().conflict() ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_CONTENT;
    return respond(req, res, status, e.getMessage());
  }

  @ExceptionHandler({NoSuchElementException.class, NoResourceFoundException.class})
  public Object notFound(Exception e, HttpServletRequest req, HttpServletResponse res) {
    return respond(req, res, HttpStatus.NOT_FOUND, "ページが見つかりません。URL をもう一度確かめてください");
  }

  @ExceptionHandler({
    MethodArgumentTypeMismatchException.class,
    MissingServletRequestParameterException.class,
    MissingRequestHeaderException.class,
    HttpMessageNotReadableException.class,
    BadRequest.class
  })
  public Object badRequest(Exception e, HttpServletRequest req, HttpServletResponse res) {
    return respond(req, res, HttpStatus.BAD_REQUEST, "入力の形が正しくありません");
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public Object method(Exception e, HttpServletRequest req, HttpServletResponse res) {
    return respond(req, res, HttpStatus.METHOD_NOT_ALLOWED, "この操作はできません");
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public Object mediaType(Exception e, HttpServletRequest req, HttpServletResponse res) {
    return respond(req, res, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "送る形式が正しくありません");
  }

  @ExceptionHandler(PaymentGateway.GatewayUnavailable.class)
  public Object gateway(Exception e, HttpServletRequest req, HttpServletResponse res) {
    log.warn("決済会社に届きません", e);
    return respond(req, res, HttpStatus.SERVICE_UNAVAILABLE, "決済会社につながりません。少し時間をおいて、もう一度お試しください");
  }

  private Object respond(
      HttpServletRequest req, HttpServletResponse res, HttpStatus status, String message) {
    if (req.getRequestURI().startsWith(req.getContextPath() + "/api/")) {
      var problem = ProblemDetail.forStatusAndDetail(status, message);
      return org.springframework.http.ResponseEntity.status(status).body(problem);
    }
    res.setStatus(status.value());
    var mav = new ModelAndView("error");
    mav.setStatus(status);
    mav.addObject("status", status.value());
    mav.addObject("message", message);
    return mav;
  }
}
