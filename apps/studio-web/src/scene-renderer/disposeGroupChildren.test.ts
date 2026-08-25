import { describe, expect, it, vi } from "vitest";
import { BufferGeometry, Group, Mesh, MeshBasicMaterial } from "three";
import { disposeGroupChildren } from "./disposeGroupChildren.js";

describe("disposeGroupChildren", () => {
  it("disposes geometry and material of every direct child", () => {
    const group = new Group();
    const mesh = new Mesh(new BufferGeometry(), new MeshBasicMaterial());
    const geometryDispose = vi.spyOn(mesh.geometry, "dispose");
    const materialDispose = vi.spyOn(mesh.material, "dispose");
    group.add(mesh);

    disposeGroupChildren(group);

    expect(geometryDispose).toHaveBeenCalledOnce();
    expect(materialDispose).toHaveBeenCalledOnce();
  });

  it("recurses into nested groups (e.g. ZoneMarker's fill mesh + edge line)", () => {
    const outer = new Group();
    const inner = new Group();
    const mesh = new Mesh(new BufferGeometry(), new MeshBasicMaterial());
    const geometryDispose = vi.spyOn(mesh.geometry, "dispose");
    inner.add(mesh);
    outer.add(inner);

    disposeGroupChildren(outer);

    expect(geometryDispose).toHaveBeenCalledOnce();
  });

  it("disposes each material in a multi-material array", () => {
    const group = new Group();
    const materials = [new MeshBasicMaterial(), new MeshBasicMaterial()];
    const mesh = new Mesh(new BufferGeometry(), materials);
    const disposeSpies = materials.map((m) => vi.spyOn(m, "dispose"));
    group.add(mesh);

    disposeGroupChildren(group);

    disposeSpies.forEach((spy) => expect(spy).toHaveBeenCalledOnce());
  });

  it("does nothing when the group is empty", () => {
    const group = new Group();
    expect(() => disposeGroupChildren(group)).not.toThrow();
  });
});
