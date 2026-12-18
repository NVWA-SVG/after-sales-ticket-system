package com.xhs.aftersales.text2sql;

import com.xhs.aftersales.text2sql.model.DqlQuerySpec;

import java.util.List;
import java.util.Map;

public interface NaturalLanguageParserPort {

    DqlQuerySpec parse(String question);

    List<Map<String, String>> listExamples();
}
