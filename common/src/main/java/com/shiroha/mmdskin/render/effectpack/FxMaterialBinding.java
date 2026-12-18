package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.render.material.ProgramSamplerLayout;
import com.shiroha.mmdskin.render.outline.StyleDepthPass;
import java.util.Objects;
import org.lwjgl.opengl.GL46C;

/** 一次绘制中复用纹理单元；普通提交逐材质切换，批量提交由材质表选择效果。 */
public final class FxMaterialBinding implements AutoCloseable {
    private final int program, enabled, selection;
    private final int[] samplers = new int[FxMaterialData.CHANNELS.length], previousUniforms = new int[FxMaterialData.CHANNELS.length];
    private final int[] sources = new int[FxMaterialData.CHANNELS.length], values = new int[FxMaterialData.CHANNELS.length], options = new int[FxMaterialData.CHANNELS.length], repeats = new int[FxMaterialData.CHANNELS.length];
    private int[] units = new int[0], previousTextures = new int[0], previousSamplers = new int[0];
    private FxEffect applied;
    private FxEffect.StylePackData.ResolvedMaterial appliedStyle;
    private boolean appliedLeatherHint;
    private boolean appliedOnce;
    private final int scene, sceneEnabled;
    private int previousSceneUnit;

    private final int styleEnabled;
    private final int styleToonParams, styleShadowTint, styleRimParams, styleRimColor;
    private final int styleHairParams, styleHairColor, styleOutlineParams, styleOutlineTint, styleToneMapParams;
    private final int styleMaterialParams;
    private final int styleShadowWarm, styleRimShadow, styleHsrParams, styleHsrFlags, styleStockingDark, styleStockingSheer;
    private final int styleRamp, styleFaceSdf;
    private final int styleDepthTex, styleDepthViewport, styleDepthInfo;
    private int previousStyleRampUniform, previousStyleSdfUniform, previousStyleDepthUniform;
    private int styleRampUnitIndex = -1, styleSdfUnitIndex = -1, styleDepthUnitIndex = -1;
    private StyleDepthPass.Capture depthCapture = StyleDepthPass.Capture.EMPTY;

    public FxMaterialBinding(boolean shadow) {
        program = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        enabled = GL46C.glGetUniformLocation(program, "FxMaterialEnabled");
        selection = GL46C.glGetUniformLocation(program, "FxSelection");
        scene = GL46C.glGetUniformLocation(program, "FxSceneColor");
        sceneEnabled = GL46C.glGetUniformLocation(program, "FxSceneEnabled");
        previousSceneUnit = scene < 0 ? 0 : GL46C.glGetUniformi(program, scene);

        styleEnabled = GL46C.glGetUniformLocation(program, "FxStyleEnabled");
        styleToonParams = GL46C.glGetUniformLocation(program, "FxStyleToonParams");
        styleShadowTint = GL46C.glGetUniformLocation(program, "FxStyleShadowTint");
        styleRimParams = GL46C.glGetUniformLocation(program, "FxStyleRimParams");
        styleRimColor = GL46C.glGetUniformLocation(program, "FxStyleRimColor");
        styleHairParams = GL46C.glGetUniformLocation(program, "FxStyleHairParams");
        styleHairColor = GL46C.glGetUniformLocation(program, "FxStyleHairColor");
        styleOutlineParams = GL46C.glGetUniformLocation(program, "FxStyleOutlineParams");
        styleOutlineTint = GL46C.glGetUniformLocation(program, "FxStyleOutlineTint");
        styleToneMapParams = GL46C.glGetUniformLocation(program, "FxStyleToneMapParams");
        styleMaterialParams = GL46C.glGetUniformLocation(program, "FxStyleMaterialParams");
        styleShadowWarm = GL46C.glGetUniformLocation(program, "FxStyleShadowWarm");
        styleRimShadow = GL46C.glGetUniformLocation(program, "FxStyleRimShadow");
        styleHsrParams = GL46C.glGetUniformLocation(program, "FxStyleHsrParams");
        styleHsrFlags = GL46C.glGetUniformLocation(program, "FxStyleHsrFlags");
        styleStockingDark = GL46C.glGetUniformLocation(program, "FxStyleStockingDark");
        styleStockingSheer = GL46C.glGetUniformLocation(program, "FxStyleStockingSheer");
        styleRamp = GL46C.glGetUniformLocation(program, "FxStyleRamp");
        styleFaceSdf = GL46C.glGetUniformLocation(program, "FxStyleFaceSdf");
        styleDepthTex = GL46C.glGetUniformLocation(program, "FxStyleDepthTex");
        styleDepthViewport = GL46C.glGetUniformLocation(program, "FxStyleDepthViewport");
        styleDepthInfo = GL46C.glGetUniformLocation(program, "FxStyleDepthInfo");
        previousStyleRampUniform = styleRamp < 0 ? 0 : GL46C.glGetUniformi(program, styleRamp);
        previousStyleSdfUniform = styleFaceSdf < 0 ? 0 : GL46C.glGetUniformi(program, styleFaceSdf);
        previousStyleDepthUniform = styleDepthTex < 0 ? 0 : GL46C.glGetUniformi(program, styleDepthTex);

        if (sceneEnabled >= 0) GL46C.glUniform1i(sceneEnabled, 0);
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (selection >= 0) GL46C.glUniform1i(selection, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (styleDepthInfo >= 0) GL46C.glUniform4f(styleDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);

        var runtime = EffectPackRuntime.active();
        if (shadow || runtime == null || (enabled < 0 && selection < 0 && styleEnabled < 0)) return;

        int rayCount = 0;
        boolean glass = false;
        if (enabled >= 0) {
            for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) {
                samplers[i] = GL46C.glGetUniformLocation(program, "FxMap" + i);
                previousUniforms[i] = samplers[i] < 0 ? 0 : GL46C.glGetUniformi(program, samplers[i]);
                sources[i] = GL46C.glGetUniformLocation(program, "FxSources[" + i + "]");
                values[i] = GL46C.glGetUniformLocation(program, "FxValues[" + i + "]");
                options[i] = GL46C.glGetUniformLocation(program, "FxOptions[" + i + "]");
                repeats[i] = GL46C.glGetUniformLocation(program, "FxRepeat[" + i + "]");
            }
            rayCount = runtime.program().effects().stream().filter(e -> e.kind() == FxEffect.Kind.RAY_MATERIAL)
                    .mapToInt(e -> (int) e.channels().values().stream().filter(c -> c.source() == 1).count()).max().orElse(0);
            glass = scene >= 0 && runtime.program().hasGlass();
            if (runtime.program().hasRay()) rayCount = Math.max(1, rayCount);
        }

        boolean needRamp = styleEnabled >= 0 && styleRamp >= 0 && runtime.program().hasStyleRamp();
        boolean needSdf = styleEnabled >= 0 && styleFaceSdf >= 0 && runtime.program().hasStyleSdf();
        if (styleEnabled >= 0 && styleDepthTex >= 0 && runtime.program().hasStyleDepthRim()) {
            depthCapture = StyleDepthPass.currentCapture();
        }
        boolean needDepth = depthCapture.valid();
        int totalUnits = rayCount + (glass ? 1 : 0) + (needRamp ? 1 : 0) + (needSdf ? 1 : 0) + (needDepth ? 1 : 0);

        if (totalUnits > 0) {
            int[] owned = java.util.Arrays.copyOf(samplers, samplers.length + 4);
            owned[samplers.length] = scene;
            owned[samplers.length + 1] = styleRamp;
            owned[samplers.length + 2] = styleFaceSdf;
            owned[samplers.length + 3] = styleDepthTex;
            units = ProgramSamplerLayout.effectUnits(program, owned, totalUnits);
            if (units.length == 0) {
                runtime.problem("samplers", "当前程序没有足够的空闲 sampler，材质扩展效果未应用。");
            } else {
                previousTextures = new int[units.length];
                previousSamplers = new int[units.length];
                int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
                for (int i = 0; i < units.length; i++) {
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + units[i]);
                    previousTextures[i] = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
                    previousSamplers[i] = GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, units[i]);
                }
                GL46C.glActiveTexture(active);
                int cursor = rayCount;
                if (glass && cursor < units.length) {
                    int unit = units[cursor++];
                    int[] viewport = new int[4];
                    GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, viewport);
                    try {
                        if (FxSceneColor.capture(unit, viewport)) {
                            GL46C.glUniform1i(scene, unit);
                            GL46C.glUniform1i(sceneEnabled, 1);
                            GL46C.glUniform4f(GL46C.glGetUniformLocation(program, "FxSceneViewport"), viewport[0], viewport[1], viewport[2], viewport[3]);
                        } else runtime.problem("glass-scene", "当前颜色目标无法用于玻璃折射；保留表面反射和 PMX 透明度。");
                    } catch (RuntimeException | Error failure) { close(); throw failure; }
                    finally { GL46C.glActiveTexture(active); }
                }
                if (needRamp && cursor < units.length) styleRampUnitIndex = cursor++;
                if (needSdf && cursor < units.length) styleSdfUnitIndex = cursor++;
                if (needDepth && cursor < units.length) {
                    styleDepthUnitIndex = cursor++;
                    int unit = units[styleDepthUnitIndex];
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                    GL46C.glBindSampler(unit, 0);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthCapture.texture());
                    GL46C.glActiveTexture(active);
                    GL46C.glUniform1i(styleDepthTex, unit);
                    if (styleDepthViewport >= 0) {
                        GL46C.glUniform4f(styleDepthViewport, depthCapture.viewportX(), depthCapture.viewportY(),
                                depthCapture.viewportWidth(), depthCapture.viewportHeight());
                    }
                    if (styleDepthInfo >= 0) {
                        GL46C.glUniform4f(styleDepthInfo, 1.0f, depthCapture.viewportWidth(), depthCapture.viewportHeight(), 0.0f);
                    }
                }
            }
        }
        try { apply(FxMaterialData.capture(-1, "")); }
        catch (RuntimeException | Error failure) { close(); throw failure; }
    }

    public void apply(FxMaterialData data) {
        FxEffect effect = data.effect();
        FxEffect.StylePackData.ResolvedMaterial resolvedStyle = data.resolvedStyle();
        boolean leatherHint = data.leatherHint();
        if (appliedOnce && effect == applied && Objects.equals(appliedStyle, resolvedStyle)
                && appliedLeatherHint == leatherHint) return;
        appliedOnce = true;
        applied = effect;
        appliedStyle = resolvedStyle;
        appliedLeatherHint = leatherHint;

        if (selection >= 0) GL46C.glUniform1i(selection, data.selection());
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (effect == null) return;

        if (effect.kind() == FxEffect.Kind.STYLE_PACK && styleEnabled >= 0 && resolvedStyle != null) {
            applyStylePack(data, resolvedStyle);
            return;
        }

        if (enabled < 0 || effect.kind() != FxEffect.Kind.RAY_MATERIAL || units.length == 0) return;
        int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        try {
            int next = 0;
            for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) {
                FxEffect.Channel channel = effect.channels().get(FxMaterialData.CHANNELS[i]);
                int from = channel == null ? (i == 9 ? -1 : 0) : channel.source(), unit = units[0];
                if (from == 1) {
                    unit = units[next++];
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                    GL46C.glBindSampler(unit, 0);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.textures()[i]);
                }
                if (samplers[i] >= 0) GL46C.glUniform1i(samplers[i], unit);
                GL46C.glUniform1i(sources[i], from);
                float[] value = channel == null ? new float[]{0} : channel.value();
                float x = value[0];
                float extra = channel == null ? 0 : i == 6 ? (value.length > 3 ? value[3] : 1) : channel.flags();
                GL46C.glUniform4f(values[i], x, value.length > 1 ? value[1] : x, value.length > 2 ? value[2] : x, extra);
                GL46C.glUniform4i(options[i], channel == null ? 0 : channel.uvFlip(), channel == null ? 0 : channel.type(),
                        channel == null ? 0 : channel.component(), channel == null ? 0 : channel.scaleMode());
                GL46C.glUniform2f(repeats[i], channel == null ? 1 : channel.repeat()[0], channel == null ? 1 : channel.repeat()[1]);
            }
            GL46C.glUniform1i(enabled, 1);
        } finally { GL46C.glActiveTexture(active); }
    }

    private void applyStylePack(FxMaterialData data, FxEffect.StylePackData.ResolvedMaterial style) {
        EffectPackRuntime runtime = EffectPackRuntime.active();
        EffectPackSettings.StyleOverrides overrides = runtime != null ? runtime.settings().styleOverrides : null;

        int toonSteps = overrides != null && overrides.toonSteps > 0 ? overrides.toonSteps : style.toonSteps();
        float softness = clamp(style.transitionSoftness() * (overrides != null ? overrides.transitionSoftnessScale : 1.0f), 0.01f, 1.0f);
        float outlineWidth = clamp(style.outlineWidthPx() * (overrides != null ? overrides.outlineWidthScale : 1.0f), 0.0f, 8.0f);
        float rimIntensity = clamp(style.rimIntensity() * (overrides != null ? overrides.rimIntensityScale : 1.0f), 0.0f, 2.0f);
        float exposure = clamp(style.exposure() * (overrides != null ? overrides.exposureScale : 1.0f), 0.1f, 8.0f);

        boolean hasRamp = styleRamp >= 0 && styleRampUnitIndex >= 0 && data.styleRampTexture() > 0;
        boolean hasSdf = styleFaceSdf >= 0 && styleSdfUnitIndex >= 0 && style.useSdf() && data.styleSdfTexture() > 0;

        int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        try {
            if (hasRamp) {
                int unit = units[styleRampUnitIndex];
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                GL46C.glBindSampler(unit, 0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.styleRampTexture());
                GL46C.glUniform1i(styleRamp, unit);
            }
            if (hasSdf) {
                int unit = units[styleSdfUnitIndex];
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                GL46C.glBindSampler(unit, 0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.styleSdfTexture());
                GL46C.glUniform1i(styleFaceSdf, unit);
            }
        } finally {
            GL46C.glActiveTexture(active);
        }

        if (styleToonParams >= 0) {
            GL46C.glUniform4f(styleToonParams, toonSteps, softness, style.rampRow(), hasRamp ? 1.0f : 0.0f);
        }
        if (styleShadowTint >= 0) {
            float[] tint = style.shadowTint();
            GL46C.glUniform4f(styleShadowTint, tint[0], tint[1], tint[2], style.shadowSaturationBoost());
        }
        if (styleRimParams >= 0) {
            float mode = "depth_offset".equals(style.rimMode()) ? 1.0f : 0.0f;
            GL46C.glUniform4f(styleRimParams, mode, style.rimPower(), rimIntensity, style.rimLitMask());
        }
        if (styleRimColor >= 0) {
            float[] color = style.rimColor();
            GL46C.glUniform4f(styleRimColor, color[0], color[1], color[2], style.skinSssIntensity());
        }
        if (styleHairParams >= 0) {
            float specModel = "angel_ring".equals(style.hairSpecularModel()) ? 1.0f
                    : "kajiya_kay".equals(style.hairSpecularModel()) ? 2.0f : 0.0f;
            GL46C.glUniform4f(styleHairParams, specModel, style.angelRingIntensity(), style.angelRingWidth(), style.faceSphereNormalBlend());
        }
        if (styleHairColor >= 0) {
            float[] hairColor = style.angelRingColor();
            GL46C.glUniform4f(styleHairColor, hairColor[0], hairColor[1], hairColor[2], style.emissiveBoost());
        }
        if (styleOutlineParams >= 0) {
            GL46C.glUniform4f(styleOutlineParams, style.outlineEnabled() ? 1.0f : 0.0f, outlineWidth,
                    style.outlineAlbedoMix(), style.useSdf() ? 1.0f : 0.0f);
        }
        if (styleOutlineTint >= 0) {
            float[] oTint = style.outlineTint();
            GL46C.glUniform4f(styleOutlineTint, oTint[0], oTint[1], oTint[2], style.sdfSoftness());
        }
        if (styleToneMapParams >= 0) {
            float op = switch (style.toneMapOp()) {
                case "aces" -> 1.0f;
                case "agx" -> 2.0f;
                case "stylized_filmic" -> 3.0f;
                case "anime_aces" -> 4.0f;
                default -> 0.0f;
            };
            GL46C.glUniform4f(styleToneMapParams, op, exposure, style.vibrance(), hasSdf ? 1.0f : 0.0f);
        }
        if (styleMaterialParams >= 0) {
            GL46C.glUniform4f(styleMaterialParams,
                    style.categoryCode(),
                    style.metallicBoost(),
                    style.bangsShadow() ? 1.0f : 0.0f,
                    data.leatherHint() ? 1.0f : 0.0f);
        }
        if (styleShadowWarm >= 0) {
            float[] warm = style.shadowWarmTint();
            GL46C.glUniform4f(styleShadowWarm, warm[0], warm[1], warm[2], style.rampCoolWarmMix());
        }
        if (styleRimShadow >= 0) {
            float[] rsColor = style.rimShadowColor();
            GL46C.glUniform4f(styleRimShadow, rsColor[0], rsColor[1], rsColor[2], style.rimShadowIntensity());
        }
        if (styleHsrParams >= 0) {
            GL46C.glUniform4f(styleHsrParams, style.rimDepthFresnelSoftness(), style.rimShadowPower(),
                    style.specularStepThreshold(), style.specularStepRoughness());
        }
        if (styleHsrFlags >= 0) {
            GL46C.glUniform4f(styleHsrFlags, style.hairViewFlowSpecular() ? 1.0f : 0.0f, style.eyeAlwaysLit(),
                    "stocking".equals(style.category()) ? 1.0f : 0.0f, style.stockingPower());
        }
        if (styleStockingDark >= 0) {
            float[] sd = style.stockingDarkTint();
            GL46C.glUniform4f(styleStockingDark, sd[0], sd[1], sd[2], "eye".equals(style.category()) ? 1.0f : 0.0f);
        }
        if (styleStockingSheer >= 0) {
            float[] ss = style.stockingSheerTint();
            GL46C.glUniform4f(styleStockingSheer, ss[0], ss[1], ss[2], style.softBandWeight());
        }
        GL46C.glUniform1i(styleEnabled, 1);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override public void close() {
        if (sceneEnabled >= 0) GL46C.glUniform1i(sceneEnabled, 0);
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (selection >= 0) GL46C.glUniform1i(selection, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (styleDepthInfo >= 0) GL46C.glUniform4f(styleDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);
        if (units.length == 0) return;
        if (scene >= 0) GL46C.glUniform1i(scene, previousSceneUnit);
        if (styleRamp >= 0) GL46C.glUniform1i(styleRamp, previousStyleRampUniform);
        if (styleFaceSdf >= 0) GL46C.glUniform1i(styleFaceSdf, previousStyleSdfUniform);
        if (styleDepthTex >= 0) GL46C.glUniform1i(styleDepthTex, previousStyleDepthUniform);
        int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < units.length; i++) {
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + units[i]);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previousTextures[i]);
            GL46C.glBindSampler(units[i], previousSamplers[i]);
        }
        for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) if (samplers[i] >= 0) GL46C.glUniform1i(samplers[i], previousUniforms[i]);
        GL46C.glActiveTexture(active);
    }
}
