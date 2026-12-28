package com.example.back_end.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record BatchDeleteRequest(@NotEmpty @Size(max = 500) List<Long> ids) {}
