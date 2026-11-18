package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.scene.SceneExtension;
import com.yuanyuan.spi.scene.ScenePlugin;
import fixture.outside.OutsideExt;
import java.util.List;

/** 结构不合格的场景包（加载时校验失败，ScenePackagesTest）。 */
public final class BadScenes {

    private BadScenes() {}

    public static final class BadCode extends ScenePlugin {
        public BadCode() {
            super("scene-bad", "Bad!", List.of("*"), Ok.class);
        }
    }

    public static final class NoRecognition extends ScenePlugin {
        public NoRecognition() {
            super("scene-bad", "bad", List.of(), Ok.class);
        }
    }

    public static final class BadRecognition extends ScenePlugin {
        public BadRecognition() {
            super("scene-bad", "bad", List.of("nonsense:x"), Ok.class);
        }
    }

    /** 另用 bmf 的水平扩展集塞进一个不是 SceneExtension 的实现：实例化出的数量与声明不符。 */
    public static final class ExtraPlainExtension extends ScenePlugin {
        public ExtraPlainExtension() {
            super("scene-bad", "bad", List.of("*"), Ok.class);
            withSolution("bad", 0, Plain.class);
        }
    }

    public static final class MissingAnnotation extends ScenePlugin {
        public MissingAnnotation() {
            super("scene-bad", "bad", List.of("*"), NoAnnotation.class);
        }
    }

    public static final class WrongPoint extends ScenePlugin {
        public WrongPoint() {
            super("scene-bad", "bad", List.of("*"), DeclaresNote.class);
        }
    }

    public static final class OutsidePoint extends ScenePlugin {
        public OutsidePoint() {
            super("scene-bad", "bad", List.of("*"), Outside.class);
        }
    }

    public static final class PriorityTooLarge extends ScenePlugin {
        public PriorityTooLarge() {
            super("scene-bad", "bad", List.of("*"), TooLarge.class);
        }
    }

    public static final class Duplicate extends ScenePlugin {
        public Duplicate() {
            super("scene-bad", "bad", List.of("*"), Ok.class, OkTwin.class);
        }
    }

    /** 与 Scenes.AlphaScene 同一个场景编码。 */
    public static final class AlphaAgain extends ScenePlugin {
        public AlphaAgain() {
            super("scene-alpha-2", "alpha", List.of("*"), Ok.class);
        }
    }

    @Extension(point = PickOneExt.class, match = "*")
    public static class Ok extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "ok";
        }
    }

    @Extension(point = PickOneExt.class, match = "*")
    public static class OkTwin extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "twin";
        }
    }

    public static class Plain extends BizExt implements PickOneExt {
        @Override
        public String pick() {
            return "plain";
        }
    }

    public static class NoAnnotation extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "none";
        }
    }

    @Extension(point = NoteExt.class, match = "*")
    public static class DeclaresNote extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "wrong";
        }
    }

    @Extension(point = OutsideExt.class, match = "*")
    public static class Outside extends SceneExtension implements OutsideExt {
        @Override
        public String run() {
            return "outside";
        }
    }

    @Extension(point = PickOneExt.class, match = "*", priority = 40_000)
    public static class TooLarge extends SceneExtension implements PickOneExt {
        @Override
        public String pick() {
            return "large";
        }
    }
}
