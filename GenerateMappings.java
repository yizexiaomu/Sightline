import java.io.File;
import java.nio.file.Path;
import net.minecraftforge.srgutils.IMappingFile;
import net.minecraftforge.srgutils.IRenamer;

/** Forge 47 uses official class names and SRG member names in production. */
public class GenerateMappings {
    public static void main(String[] args) throws Exception {
        IMappingFile mojToObf = IMappingFile.load(new File(args[0]));
        IMappingFile obfToSrg = IMappingFile.load(new File(args[1]));
        mojToObf.chain(obfToSrg).rename(new IRenamer() {
            @Override public String rename(IMappingFile.IClass cls) { return cls.getOriginal(); }
        }).write(Path.of(args[2]), IMappingFile.Format.TSRG2, false);
    }
}
