package com.example.back_end.unit.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.back_end.common.Result;
import com.example.back_end.controller.CategoryController;
import com.example.back_end.dto.response.CategoryResponse;
import com.example.back_end.service.IUserCategoryService;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
@DisplayName("CategoryController ETag / 304 Tests")
class CategoryControllerTest {

    @Mock
    IUserCategoryService userCategoryService;

    @Test
    @DisplayName("list: 客户端回传带双引号或弱 ETag 的 If-None-Match 时正确命中 304 Not Modified")
    void list_matchesQuotedAndWeakEtag_returns304() {
        CategoryController controller = new CategoryController(userCategoryService);
        List<CategoryResponse> cats = List.of(new CategoryResponse(1L, "餐饮", 0, "🍔", "#ff6b35", 0L, 1, 1, 1));
        when(userCategoryService.listAll()).thenReturn(cats);

        ResponseEntity<Result<List<CategoryResponse>>> first = controller.list(null);
        assertEquals(HttpStatus.OK, first.getStatusCode());
        String etagHeader = first.getHeaders().getETag();
        assertNotNull(etagHeader);
        assertTrue(etagHeader.startsWith("\"") && etagHeader.endsWith("\""));

        // 标准带引号 If-None-Match
        ResponseEntity<Result<List<CategoryResponse>>> second = controller.list(etagHeader);
        assertEquals(HttpStatus.NOT_MODIFIED, second.getStatusCode());
        assertNull(second.getBody());

        // 弱 ETag 格式 W/"..."
        ResponseEntity<Result<List<CategoryResponse>>> third = controller.list("W/" + etagHeader);
        assertEquals(HttpStatus.NOT_MODIFIED, third.getStatusCode());
    }
}
