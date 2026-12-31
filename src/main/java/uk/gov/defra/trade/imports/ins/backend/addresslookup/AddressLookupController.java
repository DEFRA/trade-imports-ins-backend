package uk.gov.defra.trade.imports.ins.backend.addresslookup;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;

/**
 * {@code GET /address-lookup}. Takes either {@code postcode} or {@code find}, and with neither
 * searches the configured default postcode. Exists only when {@code address-lookup.api-url} is
 * set.
 */
@RestController
@RequestMapping("/address-lookup")
@ConditionalOnProperty(prefix = "address-lookup", name = "api-url")
@Validated
@Tag(name = "Address lookup (where enabled)")
@Slf4j
class AddressLookupController {

    /** Longer than any real postcode or address fragment, and short enough not to be a payload. */
    private static final int MAX_TERM_LENGTH = 200;

    private final AddressLookupClient addressLookupClient;
    private final AddressLookupProperties properties;

    AddressLookupController(AddressLookupClient addressLookupClient, AddressLookupProperties properties) {
        this.addressLookupClient = addressLookupClient;
        this.properties = properties;
    }

    @GetMapping
    @Operation(summary = "Search the DEFRA address lookup by postcode or by find",
        description = "Searches via the federated-credential token chain. Give either postcode or "
            + "find, not both. Neither searches the configured default postcode.")
    AddressLookupResponse lookup(
        @RequestParam(required = false) @Size(max = MAX_TERM_LENGTH) String postcode,
        @RequestParam(required = false) @Size(max = MAX_TERM_LENGTH) String find) {
        if (StringUtils.hasText(postcode) && StringUtils.hasText(find)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Give either postcode or find, not both");
        }
        AddressLookupResponse.Mode mode = StringUtils.hasText(find)
            ? AddressLookupResponse.Mode.FIND
            : AddressLookupResponse.Mode.POSTCODE;
        LogFields.withTenantMessage(log.atInfo(), AddressLookupClient.searchedByMessage(mode))
            .log("Searching address lookup");
        return switch (mode) {
            case FIND -> addressLookupClient.lookupByFind(find);
            case POSTCODE -> addressLookupClient.lookupByPostcode(
                StringUtils.hasText(postcode) ? postcode : properties.defaultPostcode());
        };
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail handleBadRequest(ResponseStatusException ex) {
        ProblemDetail problemDetail =
            ProblemDetail.forStatusAndDetail(ex.getStatusCode(), ex.getReason());
        problemDetail.setType(URI.create("about:blank"));
        problemDetail.setTitle("Bad Request");
        return problemDetail;
    }
}
