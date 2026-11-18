package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import com.yuanyuan.spi.scene.SceneExtension;
import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.List;

/** 场景包测试夹具（直接在测试 classpath 上，不经包目录）：两个场景 alpha、beta 与平台默认实现。 */
public final class Scenes {

    private Scenes() {}

    /** 场景 alpha（识别 tag:plat.alpha）：PickOneExt 与 NoteExt 各一个实现。 */
    public static final class AlphaScene extends ScenePlugin {
        public AlphaScene() {
            super("scene-alpha", "alpha", List.of("tag:plat.alpha"), AlphaPick.class, AlphaNote.class);
        }
    }

    /** 场景 beta（识别 tag:plat.beta）：PickOneExt 一个实现。 */
    public static final class BetaScene extends ScenePlugin {
        public BetaScene() {
            super("scene-beta", "beta", List.of("tag:plat.beta"), BetaPick.class);
        }
    }

    @Extension(point = PickOneExt.class, match = "*")
    public static class AlphaPick extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "alpha";
        }
    }

    @Extension(point = NoteExt.class, match = "*", priority = 50)
    public static class AlphaNote extends SceneExtension implements NoteExt {
        @Override
        public String note() {
            return "alpha-note";
        }
    }

    @Extension(point = PickOneExt.class, match = "*")
    public static class BetaPick extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "beta";
        }
    }

    /** 平台默认实现：优先级比场景实现更小也排在场景实现之后。 */
    @Extension(point = PickOneExt.class, match = "*")
    public static class PlatformPick extends PlatformExtension implements PickOneExt {
        @Override
        public String pick() {
            return "platform";
        }
    }

    @Extension(point = NoteExt.class, match = "*", priority = 0)
    public static class PlatformNote extends PlatformExtension implements NoteExt {
        @Override
        public String note() {
            return "platform-note";
        }
    }
}
