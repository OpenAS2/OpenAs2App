package org.openas2.cmd.processor.restapi;

import org.openas2.cmd.CommandResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

/**
 * Turns an exception thrown while handling a REST API request into a response.
 * <p>
 * An exception that no mapper handles is passed to the HTTP container, which answers without running the response
 * filters, so the request was missing from the audit log: probing for a certificate alias that does not exist, for
 * one, left no trace. Mapping every exception keeps it in the audit log. Jersey's own exceptions (404, 405 and so on)
 * keep the response they carry; anything else becomes a 500 with the API's JSON error shape and no internal detail,
 * which is logged instead.
 */
@Provider
public class ApiExceptionMapper implements ExceptionMapper<Exception> {

    public static final String INTERNAL_ERROR_MSG = "The request could not be completed. The server log has the details.";

    private final Logger logger = LoggerFactory.getLogger(ApiExceptionMapper.class);

    @Override
    public Response toResponse(Exception exception) {
        if (exception instanceof WebApplicationException) {
            return ((WebApplicationException) exception).getResponse();
        }
        logger.error("REST API request failed: " + org.openas2.util.Logging.getExceptionMsg(exception), exception);
        return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                .entity(new CommandResult(CommandResult.TYPE_ERROR, INTERNAL_ERROR_MSG))
                .type(MediaType.APPLICATION_JSON).build();
    }
}
