package uz.sevenEdu.teacherBot.course.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.relational.core.mapping.Table;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("languages")
public class Language {
    @Id
    private Long id;
    private String name;
    private String backgroundImage;
    private String flagImage;
    private String coverImage;    // til kartasi muqovasi (16:9), admin yuklaydi
    private String description;
    private String themeColor;    // til mavzu rangi (#RRGGBB), null — standart ko'rinish
    private String flagEmoji;
    private Boolean enabled;
    private Integer orderIndex;   // ko'rsatish tartibi (admin drag&drop bilan sozlaydi)
    @Transient
    private int courseCount;
    @Transient
    private long studentCount;
    @Transient
    private long lessonCount;     // tildagi barcha kurslarning darslari soni (mobil karta)
}
