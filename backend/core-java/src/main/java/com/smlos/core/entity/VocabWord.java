package com.smlos.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("vocab_word")
public class VocabWord {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String word;
    private String wordLower;
    private String phonetic;
    private String pos;
    private String translation;
    private String definition;
    private String tags;
    private Integer collins;
    private Integer oxford;
    private Integer bnc;
    private Integer frq;
    private String exchange;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getWord() { return word; }
    public void setWord(String word) { this.word = word; }

    public String getWordLower() { return wordLower; }
    public void setWordLower(String wordLower) { this.wordLower = wordLower; }

    public String getPhonetic() { return phonetic; }
    public void setPhonetic(String phonetic) { this.phonetic = phonetic; }

    public String getPos() { return pos; }
    public void setPos(String pos) { this.pos = pos; }

    public String getTranslation() { return translation; }
    public void setTranslation(String translation) { this.translation = translation; }

    public String getDefinition() { return definition; }
    public void setDefinition(String definition) { this.definition = definition; }

    public String getTags() { return tags; }
    public void setTags(String tags) { this.tags = tags; }

    public Integer getCollins() { return collins; }
    public void setCollins(Integer collins) { this.collins = collins; }

    public Integer getOxford() { return oxford; }
    public void setOxford(Integer oxford) { this.oxford = oxford; }

    public Integer getBnc() { return bnc; }
    public void setBnc(Integer bnc) { this.bnc = bnc; }

    public Integer getFrq() { return frq; }
    public void setFrq(Integer frq) { this.frq = frq; }

    public String getExchange() { return exchange; }
    public void setExchange(String exchange) { this.exchange = exchange; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
