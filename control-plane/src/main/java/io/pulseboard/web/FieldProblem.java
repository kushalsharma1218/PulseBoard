package io.pulseboard.web;

/** A 400 about one field of the request, reported as {"error": "...", "fields": {field: message}}. */
public class FieldProblem extends RuntimeException {

    private final String field;

    public FieldProblem(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() { return field; }
}
