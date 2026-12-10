package uz.sevenEdu.teacherBot.uisettings;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

/** Ilova ko'rinish sozlamalari (bitta qator, id=1). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("ui_settings")
public class UiSettings {
    @Id
    private Integer id;
    /** "Tillar" sahifasi fon rasmi — storage nisbiy yo'li (javobda public URL). */
    private String languagesBackground;
    private LocalDateTime updatedAt;
}
