package com.logmonitor.model;

import java.util.List;

public class ParsedError {

    private final String instanceName;
    private final String timestamp;
    private final String errorType;
    private final String errorMessage;
    private final String sourceLocation;
    private final List<String> stackTrace;

    public ParsedError(String instanceName, String timestamp, String errorType,
                       String errorMessage, String sourceLocation, List<String> stackTrace) {
        this.instanceName = instanceName;
        this.timestamp = timestamp;
        this.errorType = errorType;
        this.errorMessage = errorMessage;
        this.sourceLocation = sourceLocation;
        this.stackTrace = stackTrace;
    }

    public String instanceName()     { return instanceName; }
    public String timestamp()        { return timestamp; }
    public String errorType()        { return errorType; }
    public String errorMessage()     { return errorMessage; }
    public String sourceLocation()   { return sourceLocation; }
    public List<String> stackTrace() { return stackTrace; }
}
