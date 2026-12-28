package com.example.back_end.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record BatchCreateRequest(@NotEmpty @Size(max = 500) @Valid List<TransactionRequest> items) {}
