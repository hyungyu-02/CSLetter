package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

public interface SourceRetriever {
    Source retrieve(SourceRef reference);
}
