package com.smlos.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smlos.core.entity.MistakeBookEntry;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MistakeBookMapper extends BaseMapper<MistakeBookEntry> {
}
