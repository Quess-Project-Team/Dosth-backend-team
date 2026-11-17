package com.dosth.backend.dto;
import com.dosth.backend.repository.HelperCategoryRepository.Category;
import java.util.List;
public record KycCategoriesResponse(List<Category> available,List<Category> selected,long version){}
